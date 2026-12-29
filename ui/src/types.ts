import type { SelectOption } from '@sbb-polarion/react-sbb-polarion';

// Mirrors: ch.sbb.polarion.extension.xml_repair.service.model.EntityType
export type EntityType = 'COLLECTION' | 'DOCUMENT' | 'TESTRUN' | 'WORKITEM';

// Mirrors: ch.sbb.polarion.extension.xml_repair.service.model.Issue
export interface Issue {
  metaInfo: string;
  repairer: string;
  description: string;
  // Finer-grained grouping key, absent unless the repairer sets one. OutdatedCustomFieldsRepairer sets it to
  // the attribute id, which is what lets the Purge page group, filter and count per attribute. Read it through
  // `issueGroup` rather than directly, so the fallback to `repairer` stays in one place.
  group?: string;
  // Short value the results list shows in place of the issue count, absent unless the repairer sets one.
  // ModuleStructureLinkRoleRepairer sets it to the role the document currently uses, because a document
  // either uses the selected role or does not - the count is always one.
  label?: string;
  warnings: string[];
  // Client-side annotation after repair
  repairResult?: RepairIssueResult;
}

// Mirrors: ch.sbb.polarion.extension.xml_repair.service.model.scan.ScanEntity
export interface ScanEntity {
  entityType: EntityType;
  projectId: string;
  space: string | null;
  entityId: string;
  revision: string | null;
  issues: Issue[];
  fields: Record<string, Record<string, string>>;
  subitems: ScanEntity[];
  warnings: string[];
  // Client-side flag set after all issues are repaired
  repaired?: boolean;
}

// Mirrors: ch.sbb.polarion.extension.xml_repair.service.model.scan.ScanResult
export interface ScanResult {
  items: ScanEntity[];
  report: string;
}

// Mirrors: ch.sbb.polarion.extension.xml_repair.service.model.scan.EntityRef
export interface EntityRef {
  space: string | null;
  id: string;
}

// Which of the two mutually exclusive filters the user drives the scan with: a selection of concrete
// entities (documents, collections) or a raw Lucene query. Work items and test runs only support the query.
export type FilterMode = 'SELECTION' | 'QUERY';

// Mirrors: ch.sbb.polarion.extension.xml_repair.repairers.config.UserConfigs. Booleans are what the General
// checks repairer settings send; the Structural link page sends the target role id as a string.
export type RepairerConfigValues = Record<string, Record<string, boolean | string>>;

// Mirrors: ch.sbb.polarion.extension.xml_repair.service.model.scan.ScanParams
export interface ScanParams {
  projectId: string;
  entityType: EntityType;
  entitySubtype: string | null;
  userQuery: string | null;
  entities: EntityRef[] | null;
  revision: string | null;
  sort: string | null;
  limit: number;
  repairers: string[];
  hideValid: boolean;
  configs: RepairerConfigValues;
}

// Mirrors: ch.sbb.polarion.extension.xml_repair.service.model.BaselineInfo
export interface BaselineInfo {
  revision: string;
  name: string | null;
}

// Mirrors: ch.sbb.polarion.extension.xml_repair.service.model.repair.RepairParams
export interface RepairParams {
  issueMetaInfos: string[];
  configs: RepairerConfigValues;
}

// Mirrors: ch.sbb.polarion.extension.xml_repair.service.model.repair.RepairResult
export interface RepairResult {
  issueMetaInfo: string;
  success: boolean;
  warnings: string[];
}

// Client-side result attached to individual issues after repair
export interface RepairIssueResult {
  success: boolean;
  warnings: string[];
}

// Mirrors: ch.sbb.polarion.extension.xml_repair.repairers.config.RepairerConfigMeta
export interface RepairerConfig {
  key: string;
  description: string;
  hint: string;
  type: 'BOOLEAN';
  defaultValue: boolean;
}

// Mirrors: ch.sbb.polarion.extension.xml_repair.service.model.repair.RepairerMeta
export interface Repairer {
  id: string;
  name: string;
  description: string;
  configs: RepairerConfig[];
}

// Option of the shared SearchableSelect. Re-exported under the name this app already uses, so the
// option shape cannot drift from the component that renders it.
export type IconSelectOption = SelectOption;

// Entity subtype from Polarion enumeration API
export interface EntitySubtype {
  id: string;
  name: string;
  iconURL?: string;
}

// Mirrors: ch.sbb.polarion.extension.xml_repair.service.model.TypeInfo, as returned by /link-roles.
export interface LinkRole {
  id: string;
  name: string;
  iconURL?: string;
}

// Mirrors: ch.sbb.polarion.extension.xml_repair.service.model.EntityInfo
export interface EntityInfo {
  space: string | null;
  id: string;
  name: string;
  type: string | null;
}

// Mirrors: ch.sbb.polarion.extension.xml_repair.service.model.duplicates.CustomFieldDeclaration
export interface CustomFieldDeclaration {
  position: number;
  line: number;
  attributes: Record<string, string>;
  xml: string;
  sameAsFirst: boolean;
}

// Mirrors: ch.sbb.polarion.extension.xml_repair.service.model.duplicates.DeclarationDifference
export interface DeclarationDifference {
  attribute: string;
  // One value per declaration, in their order; null where a declaration does not set the attribute.
  values: (string | null)[];
}

// Mirrors: ch.sbb.polarion.extension.xml_repair.service.model.duplicates.CustomFieldDuplicate
export interface CustomFieldDuplicate {
  location: string;
  fieldId: string;
  identical: boolean;
  declarations: CustomFieldDeclaration[];
  differences: DeclarationDifference[];
  // Client-side annotation after repair
  repairResult?: CustomFieldDuplicateRepairResult;
}

// Mirrors: ch.sbb.polarion.extension.xml_repair.service.model.duplicates.CustomFieldDuplicatesScanResult
export interface CustomFieldDuplicatesScanResult {
  files: string[];
  duplicates: CustomFieldDuplicate[];
  warnings: string[];
}

// Mirrors: ch.sbb.polarion.extension.xml_repair.service.model.duplicates.CustomFieldDuplicatesRepairParams
export interface CustomFieldDuplicatesRepairParams {
  projectId: string;
  // removeDiffering: whether the declarations of this attribute are removed even when they differ from the first
  duplicates: { location: string; fieldId: string; removeDiffering?: boolean }[];
  // The default for the duplicates which do not say it themselves. The page always says it per attribute.
  removeDiffering?: boolean;
}

// Mirrors: ch.sbb.polarion.extension.xml_repair.service.model.duplicates.CustomFieldDuplicateRepairResult
export interface CustomFieldDuplicateRepairResult {
  location: string;
  fieldId: string;
  success: boolean;
  removed: number;
  kept: number;
  message: string | null;
}
