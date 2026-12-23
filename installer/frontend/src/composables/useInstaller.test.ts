import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { JobEvent } from './useJobStream';

let send: (event: Partial<JobEvent>) => void;
vi.mock('../config/runtimeConfig', () => ({ getApiBaseUrl: () => '' }));
vi.mock('./useJobStream', () => ({
  useJobStream: () => ({ connect: (onEvent: typeof send) => { send = onEvent; }, disconnect: () => undefined })
}));
const { useInstaller } = await import('./useInstaller');

const status = (newStatus: string) => send({ type: 'status', message: newStatus, raw: { newStatus } });
let jobStatus: string;

beforeEach(() => {
  vi.stubGlobal('fetch', async (url: string) => {
    const answers: Record<string, unknown> = {
      features: { features: [], blocks: [] },
      defaults: {},
      job: { operation: 'install', status: jobStatus, cancelRequested: false },
      installation: { installed: true, generatedPasswordAvailable: true }
    };
    return { ok: true, json: async () => answers[url.split('/api/')[1]] };
  });
});

describe('opening the page again', () => {
  it('keeps the status of a job that has ended while its log is replayed', async () => {
    jobStatus = 'successful';
    const { load, job, events, busy, installation } = useInstaller();
    await load();
    status('running');
    expect(busy.value).toBe(false);
    status('successful');
    expect(job.status).toBe('successful');
    await vi.waitFor(() => expect(events.value).toHaveLength(2));
    expect(installation.generatedPasswordAvailable).toBe(true);
  });

  it('follows a job that is still running', async () => {
    jobStatus = 'running';
    const { load, job } = useInstaller();
    await load();
    status('running');
    status('successful');
    expect(job.status).toBe('successful');
  });
});
