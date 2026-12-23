<template>
  <h1>{{ title }}</h1>
  <p class="lead">{{ lead }}</p>

  <v-card>
    <div class="heading">
      <h2>{{ busy ? (installing ? phases[phase] : 'Removing SLM') : 'Result' }}</h2>
      <v-chip :color="CHIPS[status].color">{{ busy && installing ? `Step ${phase + 1} of ${phases.length}` : CHIPS[status].text }}</v-chip>
    </div>
    <v-progress-linear
      v-if="busy"
      class="mt-4"
      color="secondary"
      height="8"
      rounded
      :indeterminate="!installing || phase === 0"
      :model-value="(phase / phases.length) * 100"
      aria-label="Progress"
    />
    <ol v-if="installing" class="phases" aria-live="polite">
      <li v-for="(name, index) in phases" :key="name" :class="STATES[state(index)].class">
        <v-icon :icon="STATES[state(index)].icon" :color="STATES[state(index)].color" size="20" />
        {{ name }}
        <span v-if="state(index) === 'failed'" class="text-error">stopped here</span>
      </li>
    </ol>
    <v-alert v-if="connectionLost" type="warning" class="my-3">
      The connection to the installer was lost. The job continues.
      <template #append><v-btn size="small" variant="outlined" @click="$emit('reconnect')">Reconnect</v-btn></template>
    </v-alert>
    <v-btn class="px-1" variant="text" color="secondary" :aria-expanded="showLog" @click="showLog = !showLog">
      {{ showLog ? 'Hide log' : 'Show log' }}
    </v-btn>
    <p v-if="showLog && events.length > lines.length" class="muted">
      The last {{ lines.length }} of {{ events.length }} lines. <a :href="logUrl" target="_blank">Open the whole log</a>
    </p>
    <pre v-if="showLog" ref="log" class="log" tabindex="0"><span
      v-for="(event, index) in lines" :key="index" :class="{ error: event.level === 'error' || /^(fatal|failed|error)\b/i.test(event.message) }">{{ event.message }}
</span></pre>
  </v-card>
</template>

<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue';
import type { JobEvent } from '../composables/useJobStream';
import { getApiBaseUrl } from '../config/runtimeConfig';
import { PHASES, phaseOf } from '../wizard';

const props = defineProps<{
  operation: string;
  status: 'queued' | 'running' | 'successful' | 'failed' | 'canceled';
  cancelRequested: boolean;
  events: JobEvent[];
  connectionLost: boolean;
  lastPhase: string;
  installDirectory: string;
}>();
defineEmits<{ reconnect: [] }>();

const CHIPS = {
  queued: { text: 'Waiting', color: undefined },
  running: { text: 'Running', color: 'secondary' },
  successful: { text: 'Successful', color: 'success' },
  failed: { text: 'Failed', color: 'error' },
  canceled: { text: 'Canceled', color: 'warning' }
};
const STATES = {
  done: { class: '', icon: 'mdi-check', color: 'success' },
  running: { class: 'running', icon: 'mdi-circle-medium', color: 'secondary' },
  failed: { class: 'running', icon: 'mdi-close', color: 'error' },
  waiting: { class: 'waiting', icon: 'mdi-circle-outline', color: undefined }
};

// More lines make the page slow, the reason of a failure is at the end
const MAX_LINES = 1000;
const lines = computed(() => props.events.slice(-MAX_LINES));
const logUrl = `${getApiBaseUrl()}/api/logs`;

const installing = computed(() => props.operation === 'install');
const busy = computed(() => props.status === 'queued' || props.status === 'running');
const phases = computed(() => [...PHASES, props.lastPhase]);
const phase = computed(() => phaseOf(props.events.map((event) => event.task ?? '')));

const title = computed(() => {
  const name = installing.value ? 'installed' : 'uninstalled';
  if (busy.value) return props.cancelRequested ? 'Canceling' : `SLM is being ${name}`;
  if (props.status === 'successful') return installing.value ? 'SLM is ready' : 'SLM was uninstalled';
  if (props.status === 'canceled') return `The ${installing.value ? 'installation' : 'uninstallation'} was canceled`;
  return `SLM could not be ${name}`;
});
const lead = computed(() => {
  if (busy.value) return `You can close this page, the ${installing.value ? 'installation' : 'uninstallation'} continues.`;
  if (props.status === 'successful') {
    return installing.value ? 'You can sign in now, the last services may need another minute. The installer is not needed any more.' : `You can install it again now. The old settings with their passwords are still in ${props.installDirectory}/env.yml.`;
  }
  return installing.value
    ? 'Parts of SLM may be left on this host. Uninstall them before you try again; your entries are kept while this page is open.'
    : 'Parts of SLM may be left on this host. Try to uninstall it again.';
});

function state(index: number): keyof typeof STATES {
  if (props.status === 'successful' || index < phase.value) return 'done';
  if (index > phase.value) return 'waiting';
  return busy.value ? 'running' : 'failed';
}

const showLog = ref(props.status === 'failed');
const log = ref<HTMLElement>();
watch(() => props.status, (status) => { if (status === 'failed') showLog.value = true; });
watch([() => props.events.length, showLog], async () => {
  const element = log.value;
  // Follow the log unless the reader has scrolled up
  const atEnd = !element || element.scrollHeight - element.scrollTop - element.clientHeight < 40;
  await nextTick();
  if (atEnd && log.value) log.value.scrollTop = log.value.scrollHeight;
});
</script>
