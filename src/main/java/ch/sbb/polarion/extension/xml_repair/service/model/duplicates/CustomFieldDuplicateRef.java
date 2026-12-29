package ch.sbb.polarion.extension.xml_repair.service.model.duplicates;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Addresses a custom field declared more than once: the configuration file and the field id")
public class CustomFieldDuplicateRef {

    @Schema(description = "Repository path of the configuration file, as the scan returned it", requiredMode = Schema.RequiredMode.REQUIRED)
    private String location;

    @Schema(description = "The id of the custom field", requiredMode = Schema.RequiredMode.REQUIRED)
    private String fieldId;

    @Schema(description = "Whether to remove the subsequent declarations of this field even when they differ from the first one. Not set: as 'removeDiffering' of the request says")
    private Boolean removeDiffering;

    public CustomFieldDuplicateRef(String location, String fieldId) {
        this(location, fieldId, null);
    }

}
