import { computed, reactive, ref, shallowRef } from 'vue';
import { getApiBaseUrl } from '../config/runtimeConfig';
import type { Catalog, Errors } from '../wizard';
import { type JobEvent, useJobStream } from './useJobStream';

type JobStatus = 'idle' | 'queued' | 'running' | 'successful' | 'failed' | 'canceled';
type Job = { operation: 'install' | 'uninstall' | 'none'; status: JobStatus; cancelRequested: boolean };

/** Rejected request; fields holds the reasons per field when the API names them. */
export class ApiError extends Error {
  constructor(message: string, readonly status: number, readonly fields: Errors = {}) {
    super(message);
  }
}

async function request<T>(path: string, body?: unknown, method = body === undefined ? 'GET' : 'POST'): Promise<T> {
  const response = await fetch(`${getApiBaseUrl()}/api/${path}`, {
    method,
    ...(body === undefined ? {} : { headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) })
  });
  if (response.ok) return (await response.json()) as T;
  const detail = await response.json().then((content: { detail?: unknown }) => content.detail).catch(() => undefined);
  const fields = detail && typeof detail === 'object' && !Array.isArray(detail) ? (detail as Errors) : {};
  const message = typeof detail === 'string' ? detail : Object.values(fields).join(' ');
  throw new ApiError(message || `The installer answered with HTTP ${response.status}.`, response.status, fields);
}

const FLUSH_AFTER_MS = 150;

/** State of the installer API: what can be chosen, what is installed, and the running or last job with its log. */
export function useInstaller() {
  const catalog = shallowRef<Catalog>();
  const defaults = reactive({ slmHostname: '', slmIp: '', version: '', installDirectory: '' });
  const installation = reactive({ installed: false, slmHostname: '', slmVersion: '', generatedPasswordAvailable: false });
  const job = reactive<Job>({ operation: 'none', status: 'idle', cancelRequested: false });
  const events = shallowRef<JobEvent[]>([]);
  let received: JobEvent[] = [];
  let timer: ReturnType<typeof setTimeout> | undefined;
  const connectionLost = ref(false);
  const { connect, disconnect } = useJobStream(getApiBaseUrl);

  const busy = computed(() => job.status === 'queued' || job.status === 'running');

  async function loadInstallation() {
    Object.assign(installation, await request<typeof installation>('installation'));
  }

  // The log of an installation has more than 10,000 lines and arrives at once when the page is opened again
  function flush() {
    clearTimeout(timer);
    timer = undefined;
    events.value = [...events.value, ...received];
    received = [];
  }

  function follow() {
    clearTimeout(timer);
    timer = undefined;
    received = [];
    events.value = [];
    connectionLost.value = false;
    // The stream starts with the whole log. The status of a job that has ended is known, its old changes do not count
    const ended = !busy.value;
    connect(
      (event) => {
        received.push(event);
        timer ??= setTimeout(flush, FLUSH_AFTER_MS);
        const { newStatus, cancelRequested } = event.raw ?? {};
        if (event.type !== 'status' || ended) return;
        if (typeof cancelRequested === 'boolean') job.cancelRequested = cancelRequested;
        if (typeof newStatus === 'string') {
          job.status = newStatus as JobStatus;
          // Also a failed or canceled job may leave containers behind
          if (!busy.value) void loadInstallation().catch(() => undefined);
        }
      },
      () => {
        connectionLost.value = busy.value;
      }
    );
  }

  async function load() {
    const [features, values, last] = await Promise.all([
      request<Catalog>('features'),
      request<typeof defaults>('defaults'),
      request<Job>('job'),
      loadInstallation()
    ]);
    catalog.value = features;
    Object.assign(defaults, values);
    Object.assign(job, last);
    if (last.status !== 'idle') follow();
  }

  async function start(operation: 'install' | 'uninstall', body: unknown) {
    Object.assign(job, await request<Job>(operation, body));
    follow();
  }

  return {
    catalog,
    defaults,
    installation,
    job,
    events,
    busy,
    connectionLost,
    load,
    loadInstallation,
    reconnect: follow,
    disconnect,
    install: (body: unknown) => start('install', body),
    uninstall: (logLevel: string) => start('uninstall', { logLevel }),
    cancel: async () => Object.assign(job, await request<Job>('cancel', {})),
    stopInstaller: () => request('installer/stop', {}),
    takeGeneratedPassword: async () => (await request<{ keycloakPassword: string }>('generated-password', {})).keycloakPassword
  };
}
