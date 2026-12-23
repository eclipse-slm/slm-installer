<template>
  <v-alert v-if="password" type="warning" class="mb-4">
    Password of the Keycloak administration (user admin): <b class="mono">{{ password }}</b><br />
    Note it down, it is shown only once. Administrators of this host also find it in <span class="mono">{{ installDirectory }}/env.yml</span>.
  </v-alert>
  <v-alert v-else-if="available" type="info" class="mb-4">
    A password was generated for the Keycloak administration. It can be shown only once.
    <template #append><v-btn size="small" variant="outlined" @click="$emit('show')">Show password</v-btn></template>
  </v-alert>
</template>

<script setup lang="ts">
defineProps<{ password: string; available: boolean; installDirectory: string }>();
defineEmits<{ show: [] }>();
</script>
