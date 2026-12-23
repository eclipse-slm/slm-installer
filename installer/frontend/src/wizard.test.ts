import { describe, expect, it } from 'vitest';
import { type Catalog, PHASES, errorsOfStep, initialChoice, installRequest, neededBy, phaseOf, select, settingGroups, stepOfField } from './wizard';

const setting = (id: string, more = {}) => ({
  id, label: id, hint: '', type: 'text' as const, required: true, options: [], name: id, default: '', provided: false, ...more
});
const feature = (id: string, more = {}) => ({
  id, group: 'G', name: id, description: '', default: false, required: false, requires: [], uses: [], settings: [], ...more
});
const catalog: Catalog = {
  variant: 'Test',
  lastPhase: 'Finish',
  features: [
    feature('docs', { default: true }),
    feature('access', { required: true, settings: [setting('token', { type: 'password', provided: true })] }),
    feature('server', { settings: [setting('mode', { default: 'read' })] }),
    feature('chat', { requires: ['server'], uses: ['llm'] }),
    feature('extract', { uses: ['llm'] })
  ],
  blocks: [{ id: 'llm', name: 'Language model', description: '', settings: [setting('url', { type: 'url' }), setting('key', { type: 'password' })] }]
};
const choice = (features: Record<string, boolean> = {}, more = {}) => {
  const initial = initialChoice(catalog);
  return { ...initial, slmHostname: 'slm.example', slmIp: '10.0.0.5', password: 'pw', ...more, features: { ...initial.features, ...features } };
};

describe('features', () => {
  it('starts with the default and the always installed ones', () => {
    expect(initialChoice(catalog).features).toEqual({ docs: true, access: true, server: false, chat: false, extract: false });
  });

  it('selects what a feature needs and keeps it while it is needed', () => {
    const selected = select(catalog, {}, 'chat', true);
    expect(selected).toEqual({ chat: true, server: true });
    expect(neededBy(catalog, selected, 'server').map((item) => item.id)).toEqual(['chat']);
    expect(neededBy(catalog, select(catalog, selected, 'chat', false), 'server')).toEqual([]);
  });

  it('asks for shared settings once', () => {
    expect(settingGroups(catalog, { chat: true, extract: true, server: true }).map((group) => group.id)).toEqual(['server', 'llm']);
  });
});

describe('errors', () => {
  it('rejects a host name other computers cannot reach', () => {
    for (const slmHostname of ['', 'localhost', '127.0.0.1', 'slm.localhost']) {
      expect(errorsOfStep(0, catalog, choice({}, { slmHostname }))).toHaveProperty('slmHostname');
    }
    expect(errorsOfStep(0, catalog, choice())).toEqual({});
  });

  it('asks only for settings of selected features and not for secrets that are already set', () => {
    expect(errorsOfStep(2, catalog, choice())).toEqual({});
    expect(Object.keys(errorsOfStep(2, catalog, choice({ extract: true })))).toEqual(['url', 'key']);
  });

  it('checks the accounts', () => {
    expect(Object.keys(errorsOfStep(3, catalog, choice({}, { username: 'A b', password: '', keycloakPassword: 'short' })))).toEqual([
      'username', 'password', 'keycloakPassword'
    ]);
  });

  it('finds the step of a field the API rejects', () => {
    expect(['slmIp', 'chat', 'key', 'keycloakPassword'].map((id) => stepOfField(id, catalog))).toEqual([0, 1, 2, 3]);
  });
});

it('does not send settings of features that are not selected', () => {
  const entered = choice({}, { settings: { url: 'https://left.over', key: 'secret', mode: 'read' } });
  expect(installRequest(catalog, entered).selection.settings).toEqual({ token: '' });
});

describe('phaseOf', () => {
  it('counts a role only once its services are started', () => {
    const tasks = ['Include env role from eclipse.slm collection', 'eclipse.slm.env : SLM | ENV | Init ENV based on defaults'];
    expect(phaseOf(tasks)).toBe(0);
    tasks.push('Download SLM and Backend Docker images asynchronously', 'eclipse.slm.slm : Download images');
    expect(phaseOf(tasks)).toBe(1);
    tasks.push('Start SLM and Backend Services', 'eclipse.slm.vault : Start');
    expect(phaseOf(tasks)).toBe(2);
    tasks.push('eclipse.slm.aas : Start', 'eclipse.slm.keycloak : Add a client');
    expect(phaseOf(tasks)).toBe(4);
    tasks.push('Display installation summary', 'other_role : More');
    expect(phaseOf(tasks)).toBe(PHASES.length);
  });
});
