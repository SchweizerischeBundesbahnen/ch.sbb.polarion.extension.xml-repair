package ch.sbb.polarion.extension.xml_repair.service.model.duplicates;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

@Schema(description = "What the repair did with one custom field declared more than once")
public record CustomFieldDuplicateRepairResult(
        @Schema(description = "Repository path of the configuration file", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull String location,
        @Schema(description = "The id of the custom field", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull String fieldId,
        @Schema(description = "Whether the field is declared once now", requiredMode = Schema.RequiredMode.REQUIRED) boolean success,
        @Schema(description = "How many declarations were removed", requiredMode = Schema.RequiredMode.REQUIRED) int removed,
        @Schema(description = "How many subsequent declarations were kept: those which differ from the first one, and the last one if removing it would let a differing one take over", requiredMode = Schema.RequiredMode.REQUIRED) int kept,
        @Schema(description = "Why the field is still declared more than once, or why nothing was done", nullable = true) @Nullable String message) {
}
