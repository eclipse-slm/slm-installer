<template>
  <v-select
    v-if="setting.type === 'select'"
    v-model="value"
    :items="setting.options"
    item-title="label"
    item-value="value"
    :label="setting.label"
    :hint="hint"
    persistent-hint
    :error-messages="error"
  />
  <v-switch
    v-else-if="setting.type === 'switch'"
    v-model="value"
    true-value="true"
    false-value="false"
    :label="setting.label"
    :hint="hint"
    persistent-hint
    :error-messages="error"
  />
  <v-text-field
    v-else
    v-model="value"
    :label="setting.required ? setting.label : `${setting.label} (optional)`"
    :type="setting.type === 'password' && !visible ? 'password' : 'text'"
    :hint="hint"
    persistent-hint
    :error-messages="error"
    :placeholder="setting.provided ? 'Already set' : undefined"
    :persistent-placeholder="setting.provided"
    autocomplete="off"
    :append-inner-icon="setting.type === 'password' ? (visible ? 'mdi-eye-off-outline' : 'mdi-eye-outline') : undefined"
    @click:append-inner="visible = !visible"
  />
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import type { Setting } from '../wizard';

const props = defineProps<{ setting: Setting; error?: string }>();
const value = defineModel<string>({ default: '' });
const visible = ref(false);

const hint = computed(() =>
  [props.setting.hint, props.setting.provided ? 'Set when the installer was started, leave it empty to keep it.' : '', props.setting.name]
    .filter(Boolean)
    .join(' · ')
);
</script>
