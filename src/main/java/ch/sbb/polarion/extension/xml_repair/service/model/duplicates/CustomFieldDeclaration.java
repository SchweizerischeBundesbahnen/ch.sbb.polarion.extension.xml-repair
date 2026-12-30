package ch.sbb.polarion.extension.xml_repair.service.model.duplicates;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jetbrains.annotations.NotNull;

@Schema(description = "One declaration of a custom field in a custom fields configuration file")
public record CustomFieldDeclaration(
        @Schema(description = "Line of the file the declaration starts at, starting at 1", requiredMode = Schema.RequiredMode.REQUIRED) int line,
        @Schema(description = "The declaration as it is written in the file", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull String xml) {
}
