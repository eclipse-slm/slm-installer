<template>
  <template v-if="step === 0">
    <h1>Where will SLM run?</h1>
    <p class="lead">Users open SLM with this name, and the devices reach it with this address.</p>
    <v-card>
      <div class="fields mt-0">
        <SettingField
          v-model="choice.slmHostname"
          :setting="field('slmHostname', 'Host name', 'Must resolve to this host on every client.')"
          :error="errors.slmHostname"
        />
        <SettingField
          v-model="choice.slmIp"
          :setting="field('slmIp', 'IP address', 'Address of this host in your network.')"
          :error="errors.slmIp"
        />
      </div>
      <v-alert type="info" density="compact" class="mt-4">SLM {{ catalog.variant }} {{ version }} will be installed.</v-alert>
    </v-card>
  </template>

  <template v-else-if="step === 1">
    <h1>What do you need?</h1>
    <p class="lead">The core of SLM is always installed. Switch off what you do not need: it saves memory and settings.</p>
    <template v-for="[group, features] in featureGroups" :key="group">
      <h2 class="group">{{ group }}</h2>
      <v-card
        v-for="feature in features"
        :key="feature.id"
        tag="label"
        class="feature"
        :class="{ 'feature--on': choice.features[feature.id] }"
      >
        <div>
          <h2>{{ feature.name }}</h2>
          <p>{{ feature.description }}</p>
          <small v-if="errors[feature.id]" class="text-error">{{ errors[feature.id] }}</small>
          <small v-else-if="dependents(feature).length">Needed by {{ names(dependents(feature)) }}</small>
          <small v-else-if="missingFor(feature).length">Also switches on {{ names(missingFor(feature)) }}</small>
        </div>
        <v-switch
          :model-value="choice.features[feature.id]"
          :disabled="dependents(feature).length > 0"
          :aria-label="feature.name"
          hide-details
          @update:model-value="choice.features = select(catalog, choice.features, feature.id, Boolean($event))"
        />
      </v-card>
    </template>
  </template>

  <template v-else-if="step === 2">
    <h1>Settings of your features</h1>
    <p class="lead">
      {{ groups.length ? 'Only what the features you selected need.' : 'The features you selected need no settings. Continue with the accounts.' }}
    </p>
    <v-card v-for="group in groups" :key="group.id">
      <h2>{{ group.name }}</h2>
      <div v-if="group.description" class="muted">{{ group.description }}</div>
      <div class="fields">
        <SettingField
          v-for="setting in group.settings"
          :key="setting.id"
          v-model="choice.settings[setting.id]"
          :setting="setting"
          :error="errors[setting.id]"
        />
      </div>
    </v-card>
  </template>

  <template v-else-if="step === 3">
    <h1>First administrator</h1>
    <p class="lead">You sign in with this account after the installation and add other users.</p>
    <v-card>
      <div class="fields mt-0">
        <SettingField v-model="choice.username" :setting="field('username', 'User name')" :error="errors.username" />
        <SettingField v-model="choice.password" :setting="field('password', 'Password', '', 'password')" :error="errors.password" />
      </div>
    </v-card>
    <v-card>
      <h2>Keycloak administration</h2>
      <div class="muted">Keycloak manages the accounts. Its administrator is called admin and is not needed in daily work.</div>
      <div class="fields">
        <SettingField
          v-model="choice.keycloakPassword"
          :setting="field('keycloakPassword', 'Password', 'Left empty: a password is generated and shown at the end.', 'password', false)"
          :error="errors.keycloakPassword"
        />
      </div>
    </v-card>
  </template>

  <template v-else>
    <h1>Check and install</h1>
    <p class="lead">Nothing has been changed on this host so far.</p>
    <v-card v-for="part in summary" :key="part.title">
      <div class="heading">
        <h2>
          {{ part.title }}
          <v-chip v-if="part.incomplete" color="warning" class="ml-2">Incomplete</v-chip>
        </h2>
        <v-btn variant="text" color="secondary" :aria-label="`Change ${part.title}`" @click="$emit('go', part.step)">Change</v-btn>
      </div>
      <dl class="facts">
        <template v-for="[name, value] in part.facts" :key="name">
          <dt>{{ name }}</dt>
          <dd>{{ value }}</dd>
        </template>
      </dl>
      <div v-if="!part.facts.length" class="muted">No settings needed.</div>
    </v-card>
    <v-card>
      <h2>Log</h2>
      <div class="fields">
        <v-select v-model="choice.logLevel" :items="LOG_LEVELS" label="Level of detail" hide-details />
      </div>
    </v-card>
  </template>
</template>

<script setup lang="ts">
import { computed } from 'vue';
import SettingField from './SettingField.vue';
import {
  type Catalog,
  type Choice,
  type Errors,
  type Feature,
  type Setting,
  errorsOfStep,
  neededBy,
  select,
  settingGroups
} from '../wizard';

const props = defineProps<{ step: number; catalog: Catalog; version: string; errors: Errors }>();
const choice = defineModel<Choice>({ required: true });
defineEmits<{ go: [step: number] }>();

const LOG_LEVELS = [
  { title: 'Standard', value: 'standard' },
  { title: 'Detailed', value: 'detailed' },
  { title: 'Debug', value: 'debug' },
  { title: 'Trace', value: 'trace' }
];

const field = (id: string, label: string, hint = '', type: Setting['type'] = 'text', required = true): Setting => ({
  id, label, hint, type, required, options: [], name: '', default: '', provided: false
});

const featureGroups = computed(() => {
  const groups = new Map<string, Feature[]>();
  for (const feature of props.catalog.features.filter((item) => !item.required)) {
    groups.set(feature.group, [...(groups.get(feature.group) ?? []), feature]);
  }
  return [...groups];
});
const groups = computed(() => settingGroups(props.catalog, choice.value.features));

const names = (features: Feature[]) => features.map((feature) => feature.name).join(', ');
const dependents = (feature: Feature) => neededBy(props.catalog, choice.value.features, feature.id);
const missingFor = (feature: Feature) =>
  props.catalog.features.filter((item) => feature.requires.includes(item.id) && !choice.value.features[item.id]);

function shown(setting: Setting): string {
  const value = (choice.value.settings[setting.id] ?? '').trim();
  if (setting.type === 'password') return value ? '••••••••' : setting.provided ? 'Already set' : '–';
  if (setting.type === 'switch') return value === 'true' ? 'Yes' : 'No';
  return setting.options.find((option) => option.value === value)?.label ?? (value || '–');
}

const summary = computed(() => {
  const optional = props.catalog.features.filter((feature) => !feature.required);
  const parts: Array<{ step: number; title: string; facts: Array<[string, string]> }> = [
    { step: 0, title: 'Address', facts: [['Host name', choice.value.slmHostname], ['IP address', choice.value.slmIp]] },
    {
      step: 1,
      title: 'Features',
      facts: [
        ['Installed', names(optional.filter((feature) => choice.value.features[feature.id])) || 'Core only'],
        ['Not installed', names(optional.filter((feature) => !choice.value.features[feature.id])) || '–']
      ]
    },
    {
      step: 2,
      title: 'Settings',
      facts: groups.value.flatMap((group) => group.settings.map((setting): [string, string] => [setting.label, shown(setting)]))
    },
    {
      step: 3,
      title: 'Accounts',
      facts: [
        ['Administrator', choice.value.username],
        ['Keycloak password', choice.value.keycloakPassword ? '••••••••' : 'Is generated']
      ]
    }
  ];
  return parts.map((part) => ({
    ...part,
    incomplete: Object.keys(errorsOfStep(part.step, props.catalog, choice.value)).length > 0
  }));
});
</script>
