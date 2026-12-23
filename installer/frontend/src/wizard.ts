// What the wizard decides without the browser: which features are selected, what is still missing, how far a job is

export type Setting = {
  id: string;
  label: string;
  hint: string;
  type: 'text' | 'password' | 'url' | 'select' | 'switch';
  required: boolean;
  options: Array<{ value: string; label: string }>;
  /** Environment variable or key of env.override.yml that gets the value */
  name: string;
  default: string;
  /** Secret the installer was started with: it need not be entered */
  provided: boolean;
};

export type Feature = {
  id: string;
  group: string;
  name: string;
  description: string;
  default: boolean;
  required: boolean;
  requires: string[];
  uses: string[];
  settings: Setting[];
};

export type Block = { id: string; name: string; description: string; settings: Setting[] };
export type Catalog = { variant: string; lastPhase: string; features: Feature[]; blocks: Block[] };

export type Choice = {
  slmHostname: string;
  slmIp: string;
  features: Record<string, boolean>;
  settings: Record<string, string>;
  username: string;
  password: string;
  keycloakPassword: string;
  logLevel: string;
};

export type Errors = Record<string, string>;

export const STEPS = ['Address', 'Features', 'Settings', 'Accounts', 'Check'] as const;
export const CHECK_STEP = STEPS.length - 1;

const REQUIRED = 'Please fill in this field.';
// Same rules as backend/features.py, which checks them again
const LOOPBACK = /^(localhost|.+\.localhost|127(\.\d+){3}|::1|\[::1])\.?$/i;
const USERNAME = /^[a-z0-9._-]{1,60}$/;
const KEYCLOAK_PASSWORD = /^[A-Za-z][A-Za-z0-9._~!@%^*+=-]{7,}$/;

export function initialChoice(catalog: Catalog): Choice {
  const settings = [...catalog.features, ...catalog.blocks].flatMap((owner) => owner.settings);
  return {
    slmHostname: '',
    slmIp: '',
    features: catalog.features
      .filter((feature) => feature.required || feature.default)
      .reduce(
        (selected, { id }) => select(catalog, selected, id, true),
        Object.fromEntries(catalog.features.map(({ id }): [string, boolean] => [id, false]))
      ),
    settings: Object.fromEntries(settings.map((setting) => [setting.id, setting.default])),
    username: 'admin',
    password: '',
    keycloakPassword: '',
    logLevel: 'standard'
  };
}

/** Selected features that need this one: it cannot be switched off while they are selected. */
export function neededBy(catalog: Catalog, selected: Record<string, boolean>, id: string): Feature[] {
  return catalog.features.filter((feature) => selected[feature.id] && feature.requires.includes(id));
}

/** The selection after a click on a feature; what it needs is selected as well. */
export function select(catalog: Catalog, selected: Record<string, boolean>, id: string, on: boolean): Record<string, boolean> {
  const result = { ...selected, [id]: on };
  if (on) {
    const pending = [id];
    while (pending.length) {
      const current = pending.pop();
      for (const needed of catalog.features.find((feature) => feature.id === current)?.requires ?? []) {
        if (!result[needed]) {
          result[needed] = true;
          pending.push(needed);
        }
      }
    }
  }
  return result;
}

/** What the selected features ask for: their own settings and the blocks they share, each once. */
export function settingGroups(catalog: Catalog, selected: Record<string, boolean>): Block[] {
  // What is always needed comes first
  const features = catalog.features
    .filter((feature) => selected[feature.id])
    .sort((a, b) => Number(b.required) - Number(a.required));
  const used = new Set(features.flatMap((feature) => feature.uses));
  return [
    ...features.filter((feature) => feature.settings.length).map(({ id, name, settings }) => ({ id, name, description: '', settings })),
    ...catalog.blocks.filter((block) => used.has(block.id))
  ];
}

export function errorsOfStep(step: number, catalog: Catalog, choice: Choice): Errors {
  const errors: Errors = {};
  if (step === 0) {
    if (!choice.slmHostname.trim()) errors.slmHostname = REQUIRED;
    else if (LOOPBACK.test(choice.slmHostname.trim())) errors.slmHostname = 'Enter a name that other computers can resolve, not localhost.';
    if (!choice.slmIp.trim()) errors.slmIp = REQUIRED;
  }
  if (step === 2) {
    for (const setting of settingGroups(catalog, choice.features).flatMap((group) => group.settings)) {
      const value = (choice.settings[setting.id] ?? '').trim();
      if (!value && setting.required && !setting.provided) errors[setting.id] = REQUIRED;
      if (value && setting.type === 'url' && !/^https?:\/\/[^\s/]+/.test(value)) {
        errors[setting.id] = 'Enter an address that starts with http:// or https://.';
      }
    }
  }
  if (step === 3) {
    if (!choice.username) errors.username = REQUIRED;
    else if (!USERNAME.test(choice.username)) errors.username = 'Use lower case letters, digits, dot, hyphen and underscore.';
    if (!choice.password) errors.password = REQUIRED;
    if (choice.keycloakPassword && !KEYCLOAK_PASSWORD.test(choice.keycloakPassword)) {
      errors.keycloakPassword = 'At least 8 characters, starting with a letter; letters, digits and . _ ~ ! @ % ^ * + = -';
    }
  }
  return errors;
}

/** The step that shows a field, for an error the installer API reports. */
export function stepOfField(field: string, catalog: Catalog): number {
  if (field === 'slmHostname' || field === 'slmIp') return 0;
  if (catalog.features.some((feature) => feature.id === field)) return 1;
  if ([...catalog.features, ...catalog.blocks].some((owner) => owner.settings.some((setting) => setting.id === field))) return 2;
  return 3;
}

/** Body of POST /api/install. Settings of features that are not selected stay in the browser. */
export function installRequest(catalog: Catalog, choice: Choice) {
  const settings = settingGroups(catalog, choice.features).flatMap((group) => group.settings);
  return {
    slmHostname: choice.slmHostname.trim(),
    slmIp: choice.slmIp.trim(),
    logLevel: choice.logLevel,
    selection: {
      features: choice.features,
      settings: Object.fromEntries(settings.map((setting) => [setting.id, (choice.settings[setting.id] ?? '').trim()])),
      admin: { username: choice.username, password: choice.password },
      keycloakPassword: choice.keycloakPassword
    }
  };
}

export const PHASES = [
  'Prepare the host',
  'Download the images',
  'Vault, Consul and Keycloak',
  'Message broker and storage',
  'Asset Administration Shells',
  'SLM services'
];
const PHASE_OF_ROLE: Record<string, number> = {
  vault: 2,
  consul: 2,
  traefik: 2,
  keycloak: 2,
  rabbitmq: 3,
  minio: 3,
  aas: 4,
  monitoring: 5,
  grafana: 5,
  discovery: 5,
  irs: 5,
  slm: 5
};

/** Phase of an installation (index in PHASES, PHASES.length for the last one) from the names of its tasks. */
export function phaseOf(tasks: string[]): number {
  let phase = 0;
  let starting = false;
  for (const task of tasks) {
    if (task.startsWith('Download SLM and Backend Docker images')) phase = Math.max(phase, 1);
    // The same roles download the images first, they start their services only after this task
    else if (task.startsWith('Start SLM and Backend Services')) starting = true;
    else if (task === 'Store resulting environment file' || task === 'Display installation summary') phase = PHASES.length;
    else if (starting) phase = Math.max(phase, PHASE_OF_ROLE[/^eclipse\.slm\.(\w+) : /.exec(task)?.[1] ?? ''] ?? 0);
  }
  return phase;
}
