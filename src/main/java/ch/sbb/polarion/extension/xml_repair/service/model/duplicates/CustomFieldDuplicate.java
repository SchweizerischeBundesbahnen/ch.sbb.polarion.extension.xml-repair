package ch.sbb.polarion.extension.xml_repair.service.model.duplicates;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jetbrains.annotations.NotNull;

import java.util.List;

@Schema(description = "A custom field which one custom fields configuration file declares more than once")
public record CustomFieldDuplicate(
        @Schema(description = "Repository path of the configuration file", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull String location,
        @Schema(description = "The id of the custom field", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull String fieldId,
        @Schema(description = "Whether all declarations are the same", requiredMode = Schema.RequiredMode.REQUIRED) boolean identical,
        @Schema(description = "All declarations of the field, in the order of the file", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull List<CustomFieldDeclaration> declarations,
        @Schema(description = "What the declarations differ in. Empty if they are the same", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull List<DeclarationDifference> differences) {
}
