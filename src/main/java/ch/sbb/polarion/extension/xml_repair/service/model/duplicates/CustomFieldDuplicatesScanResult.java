package ch.sbb.polarion.extension.xml_repair.service.model.duplicates;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jetbrains.annotations.NotNull;

import java.util.List;

@Schema(description = "Result of checking the custom fields configuration files of a project for fields declared more than once")
public record CustomFieldDuplicatesScanResult(
        @Schema(description = "Repository paths of the configuration files which were checked", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull List<String> files,
        @Schema(description = "The custom fields declared more than once in one file", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull List<CustomFieldDuplicate> duplicates,
        @Schema(description = "The files which could not be checked, with the reason", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull List<String> warnings) {
}
