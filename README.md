[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?project=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair&metric=alert_status)](https://sonarcloud.io/summary/new_code?id=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair)
[![Bugs](https://sonarcloud.io/api/project_badges/measure?project=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair&metric=bugs)](https://sonarcloud.io/summary/new_code?id=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair)
[![Code Smells](https://sonarcloud.io/api/project_badges/measure?project=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair&metric=code_smells)](https://sonarcloud.io/summary/new_code?id=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?project=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair&metric=coverage)](https://sonarcloud.io/summary/new_code?id=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair)
[![Duplicated Lines (%)](https://sonarcloud.io/api/project_badges/measure?project=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair&metric=duplicated_lines_density)](https://sonarcloud.io/summary/new_code?id=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair)
[![Lines of Code](https://sonarcloud.io/api/project_badges/measure?project=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair&metric=ncloc)](https://sonarcloud.io/summary/new_code?id=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair)
[![Reliability Rating](https://sonarcloud.io/api/project_badges/measure?project=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair&metric=reliability_rating)](https://sonarcloud.io/summary/new_code?id=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair)
[![Security Rating](https://sonarcloud.io/api/project_badges/measure?project=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair&metric=security_rating)](https://sonarcloud.io/summary/new_code?id=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair)
[![Maintainability Rating](https://sonarcloud.io/api/project_badges/measure?project=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair&metric=sqale_rating)](https://sonarcloud.io/summary/new_code?id=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair)
[![Vulnerabilities](https://sonarcloud.io/api/project_badges/measure?project=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair&metric=vulnerabilities)](https://sonarcloud.io/summary/new_code?id=SchweizerischeBundesbahnen_ch.sbb.polarion.extension.xml-repair)

# Polarion ALM extension to validate and repair XML structure of different Polarion objects, at the moment - WorkItems, Documents, Collections and TestRuns.

> [!IMPORTANT]
> Starting from version 1.0.0 only latest version of Polarion is supported.
> Right now it is Polarion 2612.

## Quick start

The latest version of the extension can be downloaded from the [releases page](../../releases/latest) and installed to Polarion instance without necessity to be compiled from the sources.
The extension should be copied to `<polarion_home>/polarion/extensions/ch.sbb.polarion.extension.xml-repair/eclipse/plugins` and changes will take effect after Polarion restart.
> [!IMPORTANT]
> Don't forget to clear `<polarion_home>/data/workspace/.config` folder after extension installation/update to make it work properly.

## Documentation

- [Development Guide](./DEVELOPMENT.md) - Comprehensive guide for setting up development environment and contributing to this project
- [Contributing Guidelines](./CONTRIBUTING.md) - Guidelines for contributing to this project
- [Coding Standards](./CODING_STANDARDS.md) - Coding standards and best practices
- [Release Process](./RELEASE.md) - Information about the release process

## Installation

To install this extension, copy the JAR file `ch.sbb.polarion.extension.xml-repair-<version>.jar` to your Polarion installation directory at:
```
<polarion_home>/polarion/extensions/ch.sbb.polarion.extension.xml-repair/eclipse/plugins
```

Restart Polarion for the changes to take effect.

> **Note:** For detailed build and installation instructions, including automated installation options, see the [Development Guide](./DEVELOPMENT.md#building-the-project).

## Enabling "XML-Repair" in the Navigation Tree

1. Open the Polarion project where you want to activate the extension.
2. On the top of the project's navigation pane click ⚙ (Actions) ➙ 🔧 Administration. Project's administration page will be opened.
3. On the administration's navigation pane select Portal ➙ Topics.
4. Depending on which view type you are using choose to edit either Default or Admin view.
5. In the Topics Configuration editor, insert the following inside the `<topics>` element:
   ```xml
   …
   <topic id="xml-repair"/>
   …
   ```
6. Save changes by clicking 💾 Save.

After Polarion restart, the "XML-Repair" item will appear in the project's left navigation panel. The single
`<topic id="xml-repair"/>` entry enables it together with the pages below it:

| Page | What it does |
|---|---|
| General checks | Scans WorkItems, Documents, Collections and TestRuns for XML issues and repairs the selected ones. |
| Structural link | Finds documents whose structure link role differs from the selected one, and changes it. |
| Purge outdated data | Finds attributes which are filled on the scanned entities but no longer defined in their custom fields configuration, and clears the selected ones. |
| Custom field duplicates | Finds custom fields which a configuration file declares more than once, shows what the declarations differ in, and removes the repeats. |

Clicking "XML-Repair" itself opens an entry page that links to all of them.

### Structural link

A document structures its content with one link role, `parent` by default. The role is chosen at creation time
and is not visible afterwards, so a document created with another role looks the same but behaves differently.

1. Pick the role every document should use, then press `Scan`.
2. The results list the documents using another role, and the `Link Role` column names the role each one uses
   today. A document warns when it already holds links of the selected role.
3. Under `Existing <role> links`, choose what happens to such a link: interrupt the change and report it (the
   default), move the link to another role, ignore it and accept that Polarion drops it later, or delete it
   now.
4. Tick the documents to switch and press `Change role`.

The page scans documents only, and always on HEAD: it writes through the same path as a repair, so it obeys the
`Repair Authorization` setting below. Moving or deleting a link also saves the work item holding it.

Polarion strips a structural link by role alone, never comparing it against the document tree, so a link the
document already holds under the selected role is lost the next time its work item is saved. That is why the
default stops rather than switching silently. The other answers move, keep or remove those links, and report
which ones they touched.

### Purge outdated data

An attribute counts as outdated when it holds a value on an entity but is not part of the custom fields
configuration for that entity's type. Removing a custom field definition leaves such values behind.

1. Choose what to scan, exactly as on the General checks page, then press `Scan`.
2. The "Outdated attributes" block lists what the scan found, with how many items hold each attribute. Every
   attribute starts ticked; unticking one removes the items that only held that attribute from the results.
3. Tick the items to clean up and press `Purge`.

Purging writes through the same path as a repair, so it obeys the `Repair Authorization` setting below and is
refused for a scan pinned to a revision or baseline.

### Custom field duplicates

A custom fields configuration file (`custom-fields.xml` and its per type variants such as
`requirement-custom-fields.xml`) may declare the same custom field more than once. Polarion then logs, at startup and
whenever it reads the file again:

```
ERROR CustomFieldsConfigurationParser - For 'WorkItem requirement /default/myProject' there are duplicate fields with id 'targetVersion'
```

1. Open the page in a project and press `Scan`. The project's own configuration files are checked: work items,
   documents, test runs, test records, plans and collections, each with its type specific files. Which files
   these are is taken from Polarion's data model, not from a fixed list.
2. The results list each custom field declared more than once in one file, the lines of its declarations, and what
   they differ in, attribute by attribute. The same custom field in the global and in the project file, or in the
   generic and in a per type file, is not reported: that is how a definition is overridden.
3. Tick the custom fields to clean up and press `Repair`. Each declaration after the first one is removed if it is
   the same as the first. A declaration which differs is kept and reported, unless
   `Remove even though they differ` is ticked on the row of that custom field, below its differences. While a
   differing declaration is kept, the last one is kept too, so that the custom field stays defined as it is.

The page works in a project only. Duplicates in the global configuration or in that of a project group are not
found, neither there nor in the projects which inherit them: look for the error above in the Polarion log and
correct such a file by hand. A file which is not encoded in UTF-8 is reported and left untouched.

Polarion applies the last declaration of a custom field. Removing declarations which differ therefore changes how
the custom field is defined: the first declaration takes over. Compare the differences of the row before ticking
its option.

The repair removes the lines of the declarations and leaves the rest of the file as it is; all files changed by
one repair become one revision. It obeys the `Repair Authorization` setting below, and the user also needs the
Polarion permission to modify the administration of the project.

## Extension Configuration

1. On the top of the project's navigation pane click ⚙ (Actions) ➙ 🔧 Administration. Project's administration page will be opened.
2. On the administration's navigation pane select `XML Repair`. There is `Repair Authorization` sub-menu where you can restrict which users should have access to repair functionality. `Quick Help` section of this page contains short description about restriction logic.
3. To change configuration of XML Repair extension just edit corresponding section and press `Save` button.

## REST API

This extension provides REST API. OpenAPI Specification can be obtained [here](docs/openapi.json).
