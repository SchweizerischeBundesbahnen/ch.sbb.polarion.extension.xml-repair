package ch.sbb.polarion.extension.xml_repair.service.model.definitions;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jetbrains.annotations.NotNull;

import java.util.List;

@Schema(description = "One property in which the declarations of a custom field differ")
public record DeclarationDifference(
        @Schema(description = "The attribute which differs, or '" + NESTED_CONTENT + "' for the elements nested in the declaration", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull String attribute,
        @ArraySchema(
                arraySchema = @Schema(description = "The value in each declaration, in the order of the declarations. Null where a declaration does not set it", requiredMode = Schema.RequiredMode.REQUIRED),
                schema = @Schema(description = "The value in one declaration, null if it does not set the attribute", nullable = true)
        ) @NotNull List<String> values) {

    /** What {@link #attribute} holds when the declarations differ in what is nested in them, e.g. their parameters. */
    public static final String NESTED_CONTENT = "(nested content)";
}
