<template>
  <v-app>
    <div class="layout">
      <nav class="side" aria-label="Steps of the installation">
        <img :src="logo" alt="FabOS" />
        <p>Installer</p>
        <ol>
          <li v-for="(name, index) in STEPS" :key="name">
            <button
              type="button"
              class="step"
              :class="{ 'step--current': view === 'wizard' && index === step, 'step--done': isDone(index) }"
              :disabled="view !== 'wizard' || index > step"
              :aria-current="view === 'wizard' && index === step ? 'step' : undefined"
              :aria-label="name"
              @click="go(index)"
            >
              <i><v-icon v-if="isDone(index)" icon="mdi-check" size="16" /><template v-else>{{ index + 1 }}</template></i>
              <span>{{ name }}</span>
            </button>
          </li>
        </ol>
        <footer v-if="catalog">SLM {{ catalog.variant }}<br />{{ defaults.version }}</footer>
      </nav>

      <main class="content">
        <v-alert v-if="message" type="error" class="mb-4" closable @click:close="message = ''">{{ message }}</v-alert>

        <div v-if="view === 'loading'">
          <v-progress-circular v-if="!message" indeterminate color="secondary" aria-label="Loading" />
          <v-btn v-else @click="start">Try again</v-btn>
        </div>

        <template v-else-if="view === 'stopped'">
          <h1>The installer is stopped</h1>
          <p class="lead">You can close this page. Start the installer again to uninstall SLM.</p>
        </template>

        <template v-else-if="view === 'job'">
          <JobView
            :operation="job.operation"
            :status="job.status as 'running'"
            :cancel-requested="job.cancelRequested"
            :events="events"
            :connection-lost="connectionLost"
            :last-phase="catalog!.lastPhase"
            :install-directory="defaults.installDirectory"
            @reconnect="reconnect"
          />
          <KeycloakPassword
            v-if="job.operation === 'install' && job.status === 'successful'"
            :password="generatedPassword"
            :available="installation.generatedPasswordAvailable"
            :install-directory="defaults.installDirectory"
            @show="showPassword"
          />
          <div class="actions">
            <template v-if="busy">
              <div class="actions__end">
                <v-btn variant="outlined" color="error" :disabled="job.cancelRequested" @click="dialog = 'cancel'">
                  Cancel {{ job.operation === 'install' ? 'installation' : 'uninstallation' }}
                </v-btn>
              </div>
            </template>
            <template v-else>
              <v-btn variant="outlined" @click="dialog = 'stop'">Stop installer</v-btn>
              <div class="actions__end">
                <v-btn v-if="job.operation === 'install' && job.status === 'successful'" color="primary" :href="slmUrl" target="_blank">Open SLM</v-btn>
                <v-btn v-else-if="installation.installed" color="error" @click="dialog = 'uninstall'">Uninstall</v-btn>
                <v-btn v-else color="primary" @click="leaveJob">Back to the installation</v-btn>
              </div>
            </template>
          </div>
        </template>

        <template v-else-if="view === 'installed'">
          <h1>SLM is installed on this host</h1>
          <p class="lead">To install it again, uninstall it first.</p>
          <v-card>
            <dl v-if="installation.slmHostname || installation.slmVersion" class="facts mt-0 mb-4">
              <template v-if="installation.slmHostname">
                <dt>Address</dt>
                <dd>{{ slmUrl }}</dd>
              </template>
              <template v-if="installation.slmVersion">
                <dt>Version</dt>
                <dd>{{ installation.slmVersion }}</dd>
              </template>
            </dl>
            <v-alert type="warning">Uninstalling deletes all data of SLM on this host. Devices keep their services.</v-alert>
          </v-card>
          <KeycloakPassword
            :password="generatedPassword"
            :available="installation.generatedPasswordAvailable"
            :install-directory="defaults.installDirectory"
            @show="showPassword"
          />
          <div class="actions">
            <v-btn variant="outlined" color="error" @click="dialog = 'uninstall'">Uninstall</v-btn>
            <div class="actions__end">
              <v-btn variant="outlined" @click="dialog = 'stop'">Stop installer</v-btn>
              <v-btn v-if="installation.slmHostname" color="primary" :href="slmUrl" target="_blank">Open SLM</v-btn>
            </div>
          </div>
        </template>

        <form v-else novalidate @submit.prevent="next">
          <WizardStep v-model="choice" :step="step" :catalog="catalog!" :version="defaults.version" :errors="errors" @go="go" />
          <div class="actions">
            <v-btn v-if="step" variant="outlined" @click="go(step - 1)">Back</v-btn>
            <v-btn v-else variant="outlined" @click="dialog = 'stop'">Stop installer</v-btn>
            <div class="actions__end">
              <v-btn type="submit" color="primary" :loading="working" :disabled="step === CHECK_STEP && incomplete">
                {{ step === CHECK_STEP ? 'Install SLM' : 'Continue' }}
              </v-btn>
            </div>
          </div>
        </form>
      </main>
    </div>

    <ConfirmDialog
      :model-value="dialog !== ''"
      :title="DIALOGS[shownDialog].title"
      :text="DIALOGS[shownDialog].text"
      :confirm-text="DIALOGS[shownDialog].confirm"
      :cancel-text="shownDialog === 'cancel' ? 'Continue' : 'Cancel'"
      :confirm-color="shownDialog === 'stop' ? 'primary' : 'error'"
      :loading="working"
      @confirm="confirm"
      @cancel="dialog = ''"
    />
  </v-app>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import logo from './assets/fabos_logo.png';
import ConfirmDialog from './components/ConfirmDialog.vue';
import JobView from './components/JobView.vue';
import KeycloakPassword from './components/KeycloakPassword.vue';
import WizardStep from './components/WizardStep.vue';
import { ApiError, useInstaller } from './composables/useInstaller';
import { CHECK_STEP, STEPS, type Choice, type Errors, errorsOfStep, initialChoice, installRequest, stepOfField } from './wizard';

type Dialog = 'cancel' | 'uninstall' | 'stop';
const DIALOGS: Record<Dialog, { title: string; text: string; confirm: string }> = {
  cancel: { title: 'Cancel', text: 'Parts of SLM may be left on this host. Do you want to cancel?', confirm: 'Cancel now' },
  uninstall: { title: 'Uninstall SLM', text: 'This deletes all data of SLM on this host. It cannot be undone.', confirm: 'Uninstall' },
  stop: {
    title: 'Stop installer',
    text: 'This removes the containers of the installer and its log. SLM keeps running. Start the installer again to uninstall SLM.',
    confirm: 'Stop'
  }
};

const {
  catalog, defaults, installation, job, events, busy, connectionLost,
  load, loadInstallation, reconnect, disconnect, install, uninstall, cancel, stopInstaller, takeGeneratedPassword
} = useInstaller();

const loaded = ref(false);
const stopped = ref(false);
// The page of the last job stays until it is left; after a reload only a running or failed job is shown again
const jobShown = ref(false);
const step = ref(0);
const choice = ref<Choice>({} as Choice);
const errors = ref<Errors>({});
const message = ref('');
const working = ref(false);
const generatedPassword = ref('');
const dialog = ref<Dialog | ''>('');
const shownDialog = ref<Dialog>('stop');
watch(dialog, (value) => { if (value) shownDialog.value = value; });

const view = computed(() => {
  if (stopped.value) return 'stopped';
  if (!loaded.value) return 'loading';
  if (busy.value || jobShown.value) return 'job';
  return installation.installed ? 'installed' : 'wizard';
});
const slmUrl = computed(() => `https://${installation.slmHostname || choice.value.slmHostname}`);
const incomplete = computed(() => STEPS.some((_, index) => Object.keys(errorsOfStep(index, catalog.value!, choice.value)).length > 0));
const isDone = (index: number) => view.value === 'job' ? job.operation === 'install' : view.value === 'wizard' && index < step.value;

function report(error: unknown) {
  message.value = error instanceof ApiError ? error.message : 'The installer does not answer. Check that its containers are running.';
}

async function start() {
  message.value = '';
  try {
    await load();
    choice.value = { ...initialChoice(catalog.value!), slmHostname: defaults.slmHostname, slmIp: defaults.slmIp };
    jobShown.value = busy.value || job.status === 'failed' || job.status === 'canceled';
    loaded.value = true;
  } catch (error) {
    report(error);
  }
}

// After a rejected step the messages disappear while the fields are filled in
watch(choice, () => {
  if (Object.keys(errors.value).length) errors.value = errorsOfStep(step.value, catalog.value!, choice.value);
}, { deep: true });

async function focusFirstError() {
  await nextTick();
  document.querySelector<HTMLElement>('.v-input--error input')?.focus();
}

function go(index: number) {
  step.value = index;
  errors.value = {};
  message.value = '';
  window.scrollTo(0, 0);
}

async function next() {
  if (step.value < CHECK_STEP) {
    errors.value = errorsOfStep(step.value, catalog.value!, choice.value);
    if (Object.keys(errors.value).length) return focusFirstError();
    return go(step.value + 1);
  }
  working.value = true;
  message.value = '';
  generatedPassword.value = '';
  try {
    await install(installRequest(catalog.value!, choice.value));
    jobShown.value = true;
  } catch (error) {
    report(error);
    if (error instanceof ApiError && Object.keys(error.fields).length) {
      const { fields } = error;
      step.value = stepOfField(Object.keys(fields)[0], catalog.value!);
      errors.value = fields;
      await focusFirstError();
    } else {
      // Another job may be running or SLM may be installed by now
      await loadInstallation().catch(() => undefined);
    }
  } finally {
    working.value = false;
  }
}

async function confirm() {
  const action = dialog.value;
  working.value = true;
  message.value = '';
  try {
    if (action === 'cancel') await cancel();
    if (action === 'uninstall') {
      generatedPassword.value = '';
      await uninstall(choice.value.logLevel);
      jobShown.value = true;
    }
    if (action === 'stop') {
      await stopInstaller();
      disconnect();
      stopped.value = true;
    }
  } catch (error) {
    report(error);
  } finally {
    working.value = false;
    dialog.value = '';
  }
}

function leaveJob() {
  jobShown.value = false;
  go(Object.keys(errorsOfStep(0, catalog.value!, choice.value)).length ? 0 : step.value);
}

async function showPassword() {
  try {
    generatedPassword.value = await takeGeneratedPassword();
    installation.generatedPasswordAvailable = false;
  } catch (error) {
    report(error);
  }
}

// The person who follows the installation sees the password at once
watch(() => job.status, (status, before) => {
  if (status === 'successful' && job.operation === 'install' && before === 'running') void showPassword();
});

// Entries of the wizard would be lost
const warn = (event: BeforeUnloadEvent) => { if (view.value === 'wizard' && step.value > 0) event.preventDefault(); };
onMounted(() => {
  window.addEventListener('beforeunload', warn);
  void start();
});
onBeforeUnmount(() => {
  window.removeEventListener('beforeunload', warn);
  disconnect();
});
</script>
