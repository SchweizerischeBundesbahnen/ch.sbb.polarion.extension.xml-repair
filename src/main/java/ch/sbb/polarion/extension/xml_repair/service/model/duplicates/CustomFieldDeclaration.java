package ch.sbb.polarion.extension.xml_repair.service.model.duplicates;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jetbrains.annotations.NotNull;

import java.util.Map;

@Schema(description = "One declaration of a custom field in a custom fields configuration file")
public record CustomFieldDeclaration(
        @Schema(description = "Position of the declaration among the field declarations of the file, starting at 1", requiredMode = Schema.RequiredMode.REQUIRED) int position,
        @Schema(description = "Line of the file the declaration starts at, starting at 1", requiredMode = Schema.RequiredMode.REQUIRED) int line,
        @Schema(description = "The attributes of the declaration, by name", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull Map<String, String> attributes,
        @Schema(description = "The declaration as it is written in the file", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull String xml,
        @Schema(description = "Whether the declaration is the same as the first one of this field", requiredMode = Schema.RequiredMode.REQUIRED) boolean sameAsFirst) {
}
