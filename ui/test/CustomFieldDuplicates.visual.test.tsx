import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render } from 'vitest-browser-react';
import { page } from 'vitest/browser';
import App from '../src/App';
import { CUSTOM_FIELD_DUPLICATES_REPAIR_RESULT, CUSTOM_FIELD_DUPLICATES_SCAN_RESULT } from './fixtures';
import { type Route, installFetchMock } from './mockFetch';
import { settleBeforeCapture, settleLayout } from './visualHelpers';

// Docker-only snapshots of the Custom field duplicates page: the initial state with the scope, the two
// duplicated custom fields a scan found - one repeated as it is, one with differences and the choice to remove them
// anyway - and the same table after a repair which removed the first and kept the differing declaration of the second.

const origUrl = window.location.pathname + window.location.search;

const routes = (): Route[] => [
  { method: 'GET', match: /\/custom-field-duplicates\?/, json: CUSTOM_FIELD_DUPLICATES_SCAN_RESULT },
  { method: 'POST', match: /\/custom-field-duplicates\/repair$/, json: CUSTOM_FIELD_DUPLICATES_REPAIR_RESULT },
];

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  window.history.replaceState({}, '', origUrl);
  document.cookie.split('; ').forEach((c) => {
    const name = c.split('=')[0];
    if (name.startsWith('xmlRepair_')) document.cookie = `${name}=; path=/; max-age=0`;
  });
  window.top?.document.querySelectorAll('script[id$="-breadcrumb-bridge"]').forEach((s) => s.remove());
});

const button = (label: string) =>
  Array.from(document.querySelectorAll<HTMLButtonElement>('button')).find((b) =>
    (b.textContent ?? '').trim().startsWith(label),
  )!;

async function mount() {
  installFetchMock(routes());
  // embedded=true mirrors how the navigation node opens the page in Polarion.
  window.history.replaceState({}, '', '?feature=custom-field-duplicates&projectId=elibrary&embedded=true');
  render(<App />);
  await vi.waitFor(() => expect(document.querySelector('.form-section')).not.toBeNull());
}

async function runScan() {
  button('Scan').click();
  await vi.waitFor(() => expect(document.querySelector('.definitions-table')).not.toBeNull());
}

async function captureApp(name: string) {
  const app = document.querySelector('.app') as HTMLElement;
  await settleLayout();
  await page.viewport(1280, Math.ceil(app.scrollHeight) + 40);
  await settleBeforeCapture();
  await expect(page.elementLocator(app)).toMatchScreenshot(name);
}

describe.skipIf(!__PIXEL_REFERENCES__)('Custom field duplicates page visual', () => {
  it('initial (scope)', async () => {
    await mount();
    await captureApp('custom-field-duplicates-initial');
  });

  it('results (an identical and a differing duplicate)', async () => {
    await mount();
    await runScan();
    await captureApp('custom-field-duplicates-results');
  });

  it('after repair (one repaired, one kept because it differs)', async () => {
    await mount();
    await runScan();
    document.querySelector<HTMLInputElement>('input[aria-label="Select all custom fields"]')!.click();
    await vi.waitFor(() => expect(button('Repair').disabled).toBe(false));
    button('Repair').click();
    await vi.waitFor(() => expect(document.querySelector('.row-fixed')).not.toBeNull());
    // The outcome also raises a toast, which floats over the results and fades on its own timer. Dropping it
    // keeps the capture to what stays on the page, as the Structural link captures do.
    document.querySelectorAll('[data-sonner-toaster]').forEach((el) => el.remove());
    await captureApp('custom-field-duplicates-repaired');
  });
});
