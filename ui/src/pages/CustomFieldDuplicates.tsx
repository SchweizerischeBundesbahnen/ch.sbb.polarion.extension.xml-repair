import { useEffect, useRef, useState } from 'react';
import { PageLayout } from '@sbb-polarion/react-sbb-polarion';
import { toast } from 'sonner';
import useRemote from '../services/useRemote';
import type {
  CustomFieldDuplicateRepairResult,
  CustomFieldDuplicatesRepairParams,
  CustomFieldDuplicatesScanResult,
  DeclarationDifference,
} from '../types';

const REMOVE_DIFFERING_LABEL = 'Remove even though they differ';

const REMOVE_DIFFERING_HELP =
  'By default only a declaration which is the same as the first one is removed, and only if the custom field stays ' +
  'defined as it is. With this ticked every ' +
  'declaration of this custom field after the first one is removed. Polarion applies the last declaration of a ' +
  'custom field, so this changes how the custom field is defined: the first declaration takes over.';

const NOT_SET = '(not set)';

/** What identifies a row: a custom field id is unique within one file only. */
const keyOf = (duplicate: { location: string; fieldId: string }) => `${duplicate.location}\n${duplicate.fieldId}`;

async function errorMessage(response: Response): Promise<string> {
  const data = await response.json().catch(() => null);
  return data?.message || data?.errorMessage || `Request failed with status ${response.status}`;
}

function DifferenceList({ differences }: { differences: DeclarationDifference[] }) {
  return (
    <ul className="definition-differences">
      {differences.map((difference) => (
        <li key={difference.attribute}>
          <span className="definition-difference-attribute">{difference.attribute}:</span>{' '}
          {difference.values.map((value, index) => (
            <span key={index}>
              {index > 0 && <span className="definition-difference-separator"> / </span>}
              <span className={value === null ? 'definition-difference-unset' : 'definition-difference-value'}>
                {value ?? NOT_SET}
              </span>
            </span>
          ))}
        </li>
      ))}
    </ul>
  );
}

function RepairOutcome({ result }: { result: CustomFieldDuplicateRepairResult }) {
  if (result.success) {
    return <div className="definition-outcome fixed-badge">Repaired, {result.removed} removed</div>;
  }
  return (
    <div className="definition-outcome definition-outcome-failed">
      {result.removed > 0 && `${result.removed} removed. `}
      {result.message ?? 'Repair failed. Please try one more time or contact the administrator'}
    </div>
  );
}

/**
 * Custom field duplicates: finds the custom fields which a custom fields configuration file declares more
 * than once - what Polarion reports at startup as "there are duplicate fields with id ..." - shows what the
 * declarations differ in, and removes the ones after the first.
 *
 * Unlike the other pages this one has no entities to pick: it checks the project's own configuration files. So it
 * talks to its own two endpoints rather than to the scan and repair jobs. It works in a project only: the global
 * configuration and that of a project group are shared by the projects below them.
 */
export default function CustomFieldDuplicates() {
  const { sendRequest } = useRemote();
  const [projectId] = useState(() => String(new URLSearchParams(window.location.search).get('projectId') || ''));
  const [scanning, setScanning] = useState(false);
  const [repairing, setRepairing] = useState(false);
  const [result, setResult] = useState<CustomFieldDuplicatesScanResult | null>(null);
  const [selected, setSelected] = useState<Set<string>>(new Set());
  // The custom fields whose declarations are removed even though they differ. Decided row by row, next to the
  // differences it is about, and never remembered: it changes how a custom field is defined.
  const [removeDiffering, setRemoveDiffering] = useState<Set<string>>(new Set());
  const [error, setError] = useState<string | null>(null);
  // A response is dropped once the page is gone; the repair itself still runs to its end on the server.
  const unmountedRef = useRef(false);

  useEffect(() => {
    unmountedRef.current = false;
    return () => {
      unmountedRef.current = true;
    };
  }, []);

  // A repaired custom field is declared once now, so there is nothing left to select on its row.
  const selectable = (result?.duplicates ?? []).filter((duplicate) => !duplicate.repairResult?.success);
  const allSelected = selectable.length > 0 && selectable.every((duplicate) => selected.has(keyOf(duplicate)));

  const toggle = (key: string) => {
    const next = new Set(selected);
    if (next.has(key)) next.delete(key);
    else next.add(key);
    setSelected(next);
  };

  const toggleRemoveDiffering = (key: string) => {
    const next = new Set(removeDiffering);
    if (next.has(key)) {
      next.delete(key);
    } else {
      next.add(key);
      // Ticking it says the custom field is to be repaired, so its row is selected along.
      setSelected(new Set(selected).add(key));
    }
    setRemoveDiffering(next);
  };

  const toggleAll = () => {
    setSelected(allSelected ? new Set() : new Set(selectable.map(keyOf)));
  };

  const handleScan = async () => {
    setError(null);
    setResult(null);
    setSelected(new Set());
    setRemoveDiffering(new Set());
    setScanning(true);
    try {
      const response = await sendRequest({
        method: 'GET',
        url: `/custom-field-duplicates?projectId=${encodeURIComponent(projectId)}`,
      });
      if (unmountedRef.current) return;
      if (!response.ok) {
        throw new Error(await errorMessage(response));
      }
      setResult((await response.json()) as CustomFieldDuplicatesScanResult);
    } catch (e) {
      const msg = (e as Error).message;
      setError(msg);
      toast.error(msg);
    } finally {
      setScanning(false);
    }
  };

  const handleRepair = async () => {
    if (!result) return;
    const duplicates = selectable
      .filter((duplicate) => selected.has(keyOf(duplicate)))
      .map((duplicate) => ({
        location: duplicate.location,
        fieldId: duplicate.fieldId,
        removeDiffering: removeDiffering.has(keyOf(duplicate)),
      }));
    if (duplicates.length === 0) return;

    setError(null);
    setRepairing(true);
    try {
      const response = await sendRequest({
        method: 'POST',
        url: '/custom-field-duplicates/repair',
        contentType: 'application/json',
        body: JSON.stringify({ projectId, duplicates } satisfies CustomFieldDuplicatesRepairParams),
      });
      if (unmountedRef.current) return;
      if (!response.ok) {
        throw new Error(await errorMessage(response));
      }
      const repairResults = (await response.json()) as CustomFieldDuplicateRepairResult[];
      const byKey = new Map(repairResults.map((repairResult) => [keyOf(repairResult), repairResult]));
      setResult((prev) =>
        prev
          ? {
              ...prev,
              duplicates: prev.duplicates.map((duplicate) => {
                const repairResult = byKey.get(keyOf(duplicate));
                return repairResult ? { ...duplicate, repairResult } : duplicate;
              }),
            }
          : prev,
      );
      setSelected(new Set());

      const successCount = repairResults.filter((r) => r.success).length;
      const failCount = repairResults.length - successCount;
      if (successCount === 0) {
        toast.error('Repair failed');
      } else if (failCount === 0) {
        toast.success(`${successCount} custom field(s) repaired successfully`);
      } else {
        toast.warning(`${successCount} custom field(s) repaired, ${failCount} not repaired`);
      }
    } catch (e) {
      const msg = (e as Error).message;
      setError(msg);
      toast.error(msg);
    } finally {
      setRepairing(false);
    }
  };

  const selectedCount = selectable.filter((duplicate) => selected.has(keyOf(duplicate))).length;

  return (
    <PageLayout>
      <div className="xml-repair-app">
        <div className="layout-columns">
          <div className="panel-left" inert={repairing}>
            <div className="form-section">
              <div className="form-row">
                <span className="definitions-scope-label">Configuration</span>
                <span className="definitions-scope">{projectId ? `Project ${projectId}` : 'No project'}</span>
                <span
                  className="help-icon"
                  title="The custom fields configuration files of the project are checked: work items, documents, test runs, test records, plans and collections, with their type specific variants. What the project inherits from its project group or from the global configuration is not checked."
                />
              </div>
            </div>

            <div className="actions">
              <button className="btn btn-scan" onClick={handleScan} disabled={!projectId || scanning || repairing}>
                {scanning ? 'Scanning...' : 'Scan'}
              </button>
              {result && result.duplicates.length > 0 && (
                <button
                  className="btn btn-repair"
                  onClick={handleRepair}
                  disabled={selectedCount === 0 || repairing || scanning}
                  title={
                    selectedCount === 0 && !repairing ? 'Please select at least one custom field to be repaired' : ''
                  }
                >
                  {repairing
                    ? 'Repairing...'
                    : selectedCount > 0
                      ? `Repair (custom fields: ${selectedCount})`
                      : 'Repair'}
                </button>
              )}
            </div>
          </div>

          <div className="panel-right">
            {!scanning && !result && !error && (
              <div className="panel-right-placeholder">
                {projectId
                  ? "Initiate the check of the custom fields configuration with 'Scan' button"
                  : 'Open this page in a project to check its custom fields configuration.'}
              </div>
            )}

            {scanning && <div className="panel-right-placeholder">Scanning...</div>}

            {error && <div className="error-message">{error}</div>}

            {result && (
              <div className="results-section">
                <p className="definitions-summary">
                  {result.files.length} configuration file(s) checked, {result.duplicates.length} custom field(s)
                  declared more than once.
                </p>
                {result.warnings.length > 0 && (
                  <div className="warnings">
                    {result.warnings.map((warning) => (
                      <div className="warning-item" key={warning}>
                        {warning}
                      </div>
                    ))}
                  </div>
                )}
                {result.duplicates.length > 0 && (
                  <table
                    className={`sbb-table sbb-table--grid sbb-table--compact issues-table definitions-table${repairing ? ' disabled' : ''}`}
                  >
                    <thead>
                      <tr>
                        <th className="col-checkbox">
                          <input
                            type="checkbox"
                            aria-label="Select all custom fields"
                            checked={allSelected}
                            disabled={selectable.length === 0}
                            onChange={toggleAll}
                          />
                        </th>
                        <th>Configuration file</th>
                        <th>Custom field</th>
                        <th>Declarations</th>
                        <th>Differences</th>
                      </tr>
                    </thead>
                    <tbody>
                      {result.duplicates.map((duplicate) => {
                        const key = keyOf(duplicate);
                        const repaired = duplicate.repairResult?.success === true;
                        const rowClass = duplicate.repairResult ? (repaired ? 'row-fixed' : 'row-failed') : '';
                        return (
                          <tr key={key} className={rowClass}>
                            <td className="col-checkbox">
                              <input
                                type="checkbox"
                                aria-label={`Select custom field ${duplicate.fieldId}`}
                                checked={selected.has(key)}
                                disabled={repaired}
                                onChange={() => toggle(key)}
                              />
                            </td>
                            <td className="definition-location">{duplicate.location}</td>
                            <td>{duplicate.fieldId}</td>
                            <td
                              title={duplicate.declarations
                                .map((declaration) => `Line ${declaration.line}: ${declaration.xml}`)
                                .join('\n')}
                            >
                              {duplicate.declarations.length} (lines{' '}
                              {duplicate.declarations.map((declaration) => declaration.line).join(', ')})
                            </td>
                            <td>
                              {duplicate.identical ? (
                                <span className="definition-identical">None, the declarations are the same</span>
                              ) : (
                                <DifferenceList differences={duplicate.differences} />
                              )}
                              {!duplicate.identical && !repaired && (
                                <label className="definition-remove-differing" title={REMOVE_DIFFERING_HELP}>
                                  <input
                                    type="checkbox"
                                    aria-label={`${REMOVE_DIFFERING_LABEL}: ${duplicate.fieldId}`}
                                    checked={removeDiffering.has(key)}
                                    onChange={() => toggleRemoveDiffering(key)}
                                  />
                                  {REMOVE_DIFFERING_LABEL}
                                </label>
                              )}
                              {duplicate.repairResult && <RepairOutcome result={duplicate.repairResult} />}
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                )}
              </div>
            )}
          </div>
        </div>
      </div>
    </PageLayout>
  );
}
