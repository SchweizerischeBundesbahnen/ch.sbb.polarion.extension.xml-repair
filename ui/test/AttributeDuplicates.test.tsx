import { pageViolations } from '@sbb-polarion/react-sbb-polarion/testing';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render } from 'vitest-browser-react';
import App from '../src/App';
import type { DuplicateFieldsRepairParams } from '../src/types';
import { ATTRIBUTE_DUPLICATES_REPAIR_RESULT, ATTRIBUTE_DUPLICATES_SCAN_RESULT } from './fixtures';
import { type FetchMock, type Route, installFetchMock, jsonResponse } from './mockFetch';

// The Attribute duplicates page. It has no entities and no jobs: one GET lists the attributes a
// configuration file declares more than once, one POST removes the repeats of the ticked ones.

const origUrl = window.location.pathname + window.location.search;

const SCAN: Route = {
  method: 'GET',
  match: /\/field-definitions\/duplicates\?/,
  json: ATTRIBUTE_DUPLICATES_SCAN_RESULT,
};
const REPAIR: Route = {
  method: 'POST',
  match: /\/field-definitions\/duplicates\/repair$/,
  json: ATTRIBUTE_DUPLICATES_REPAIR_RESULT,
};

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

// Matched by prefix: the repair button appends the selected count once something is ticked.
const button = (label: string): HTMLButtonElement => {
  const found = Array.from(document.querySelectorAll<HTMLButtonElement>('button')).find((b) =>
    (b.textContent ?? '').trim().startsWith(label),
  );
  if (!found) throw new Error(`button "${label}" not found`);
  return found;
};

const checkbox = (label: string): HTMLInputElement => {
  const found = document.querySelector<HTMLInputElement>(`input[aria-label="${label}"]`);
  if (!found) throw new Error(`checkbox "${label}" not found`);
  return found;
};

const rows = () => Array.from(document.querySelectorAll<HTMLTableRowElement>('.definitions-table tbody tr'));

async function mount(routes: Route[] = [SCAN, REPAIR], query = 'projectId=elibrary&'): Promise<FetchMock> {
  const fetchMock = installFetchMock(routes);
  window.history.replaceState({}, '', `?feature=attribute-duplicates&${query}embedded=true`);
  render(<App />);
  await vi.waitFor(() => expect(document.querySelector('.form-section')).not.toBeNull());
  return fetchMock;
}

async function runScan() {
  button('Scan').click();
  await vi.waitFor(() => expect(document.querySelector('.definitions-summary')).not.toBeNull());
}

const repairBody = (fetchMock: FetchMock): DuplicateFieldsRepairParams => {
  const call = fetchMock.mock.calls.find(([url, init]) => String(url).endsWith('/repair') && init?.method === 'POST');
  if (!call) throw new Error('no repair request');
  return JSON.parse(String(call[1]?.body));
};

describe('Attribute duplicates page', () => {
  it('names the scope it checks and scans nothing on its own', async () => {
    const fetchMock = await mount();

    expect(document.querySelector('.definitions-scope')?.textContent).toBe('Project elibrary');
    expect(document.querySelector('.panel-right-placeholder')).not.toBeNull();
    expect(fetchMock).not.toHaveBeenCalled();
    expect(await pageViolations()).toEqual([]);
  });

  it('checks nothing outside a project', async () => {
    const fetchMock = await mount([SCAN, REPAIR], 'projectId=&');

    expect(document.querySelector('.definitions-scope')?.textContent).toBe('No project');
    expect(document.querySelector('.panel-right-placeholder')?.textContent).toContain('Open this page in a project');
    expect(button('Scan').disabled).toBe(true);
    button('Scan').click();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('lists the duplicated attributes with their differences', async () => {
    const fetchMock = await mount();
    await runScan();

    expect(String(fetchMock.mock.calls[0][0])).toContain('/field-definitions/duplicates?projectId=elibrary');
    expect(document.querySelector('.definitions-summary')?.textContent).toContain('2 configuration file(s) checked');
    expect(document.querySelector('.definitions-summary')?.textContent).toContain('2 attribute(s) declared');
    expect(rows().length).toBe(2);
    expect(rows()[0].textContent).toContain('targetVersion');
    expect(rows()[0].textContent).toContain('2 (lines 3, 5)');
    expect(rows()[0].textContent).toContain('None, the declarations are the same');
    expect(rows()[1].textContent).toContain('reqType');
    const differences = Array.from(rows()[1].querySelectorAll('.definition-differences li')).map(
      (li) => li.textContent,
    );
    expect(differences).toEqual([
      'name: Requirement Type / Req Type',
      'required: true / (not set)',
      'type: enum:reqtype / string',
    ]);
    expect(await pageViolations()).toEqual([]);
  });

  it('reports a clean configuration without a table', async () => {
    await mount([{ ...SCAN, json: { files: ['/elibrary/a-custom-fields.xml'], duplicates: [], warnings: [] } }]);
    await runScan();

    expect(document.querySelector('.definitions-summary')?.textContent).toContain('0 attribute(s) declared');
    expect(document.querySelector('.definitions-table')).toBeNull();
    expect(() => button('Repair')).toThrow();
  });

  it('shows the files which could not be checked', async () => {
    await mount([
      { ...SCAN, json: { files: ['/f.xml'], duplicates: [], warnings: ['/f.xml: The file is not well-formed XML'] } },
    ]);
    await runScan();

    expect(document.querySelector('.warning-item')?.textContent).toBe('/f.xml: The file is not well-formed XML');
  });

  it('shows the error of a failed scan', async () => {
    await mount([{ ...SCAN, respond: () => jsonResponse({ message: 'Project not found' }, 404) }]);
    button('Scan').click();

    await vi.waitFor(() => expect(document.querySelector('.error-message')?.textContent).toBe('Project not found'));
    expect(document.querySelector('.definitions-summary')).toBeNull();
  });

  it('repairs only the ticked attributes, keeping differing declarations by default', async () => {
    const fetchMock = await mount();
    await runScan();

    expect(button('Repair').disabled).toBe(true);
    checkbox('Select attribute targetVersion').click();
    await vi.waitFor(() => expect(button('Repair').textContent).toBe('Repair (attributes: 1)'));
    button('Repair').click();

    await vi.waitFor(() => expect(rows()[0].className).toBe('row-fixed'));
    expect(repairBody(fetchMock)).toEqual({
      projectId: 'elibrary',
      duplicates: [
        {
          location: '/elibrary/.polarion/tracker/fields/requirement-custom-fields.xml',
          fieldId: 'targetVersion',
          removeDiffering: false,
        },
      ],
    });
    expect(rows()[0].textContent).toContain('Repaired, 1 removed');
    expect(checkbox('Select attribute targetVersion').disabled).toBe(true);
    // the route answers for both attributes, but only the ticked one was asked for and is on display as repaired
    expect(rows()[1].className).toBe('row-failed');
  });

  it('selects everything with the header checkbox and shows what was kept', async () => {
    const fetchMock = await mount();
    await runScan();

    checkbox('Select all attributes').click();
    await vi.waitFor(() => expect(button('Repair').textContent).toBe('Repair (attributes: 2)'));
    button('Repair').click();

    await vi.waitFor(() => expect(rows()[1].className).toBe('row-failed'));
    expect(repairBody(fetchMock).duplicates.map((duplicate) => duplicate.removeDiffering)).toEqual([false, false]);
    expect(rows()[1].textContent).toContain('1 subsequent declaration differs from the first one and was kept.');
    // the attribute which is still duplicated can be ticked again, the repaired one cannot
    checkbox('Select all attributes').click();
    await vi.waitFor(() => expect(button('Repair').textContent).toBe('Repair (attributes: 1)'));
    checkbox('Select all attributes').click();
    await vi.waitFor(() => expect(button('Repair').textContent).toBe('Repair'));
  });

  it('offers to remove differing declarations only on the row whose declarations differ', async () => {
    await mount();
    await runScan();

    expect(document.querySelector('input[aria-label="Remove even though they differ: targetVersion"]')).toBeNull();
    expect(checkbox('Remove even though they differ: reqType').checked).toBe(false);
    expect(rows()[1].textContent).toContain('Remove even though they differ');
  });

  it('removes differing declarations of the attribute it is ticked for, and selects that attribute', async () => {
    const fetchMock = await mount([
      SCAN,
      {
        ...REPAIR,
        json: [
          ATTRIBUTE_DUPLICATES_REPAIR_RESULT[0],
          { ...ATTRIBUTE_DUPLICATES_REPAIR_RESULT[1], success: true, removed: 1, kept: 0, message: null },
        ],
      },
    ]);
    await runScan();
    checkbox('Remove even though they differ: reqType').click();
    await vi.waitFor(() => expect(button('Repair').textContent).toBe('Repair (attributes: 1)'));
    expect(checkbox('Select attribute reqType').checked).toBe(true);
    checkbox('Select attribute targetVersion').click();
    await vi.waitFor(() => expect(button('Repair').textContent).toBe('Repair (attributes: 2)'));
    button('Repair').click();

    await vi.waitFor(() => expect(rows()[1].className).toBe('row-fixed'));
    const body = repairBody(fetchMock);
    expect(body.duplicates.map(({ fieldId, removeDiffering }) => [fieldId, removeDiffering])).toEqual([
      ['targetVersion', false],
      ['reqType', true],
    ]);
    expect(body.removeDiffering).toBeUndefined();
    // a repaired attribute has no declarations left to decide about
    expect(document.querySelector('input[aria-label="Remove even though they differ: reqType"]')).toBeNull();
  });

  it('forgets the choice with a new scan and does not remember it in a cookie', async () => {
    await mount();
    await runScan();
    checkbox('Remove even though they differ: reqType').click();
    await vi.waitFor(() => expect(checkbox('Remove even though they differ: reqType').checked).toBe(true));
    expect(document.cookie).not.toContain('removeDiffering');

    await runScan();
    await vi.waitFor(() => expect(checkbox('Remove even though they differ: reqType').checked).toBe(false));
    expect(checkbox('Select attribute reqType').checked).toBe(false);
  });

  it('shows the error of a refused repair and leaves the rows as they were', async () => {
    await mount([SCAN, { ...REPAIR, respond: () => jsonResponse({ message: 'Repair operation is restricted' }, 401) }]);
    await runScan();
    checkbox('Select attribute targetVersion').click();
    await vi.waitFor(() => expect(button('Repair').disabled).toBe(false));
    button('Repair').click();

    await vi.waitFor(() =>
      expect(document.querySelector('.error-message')?.textContent).toBe('Repair operation is restricted'),
    );
    expect(rows()[0].className).toBe('');
  });

  it('reports a repair in which nothing succeeded', async () => {
    await mount([SCAN, { ...REPAIR, json: [ATTRIBUTE_DUPLICATES_REPAIR_RESULT[1]] }]);
    await runScan();
    checkbox('Select attribute reqType').click();
    await vi.waitFor(() => expect(button('Repair').disabled).toBe(false));
    button('Repair').click();

    await vi.waitFor(() => expect(rows()[1].className).toBe('row-failed'));
    await vi.waitFor(() => expect(document.body.textContent).toContain('Repair failed'));
  });
});
