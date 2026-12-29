package ch.sbb.polarion.extension.xml_repair.service.model.definitions;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class DuplicateFieldsRepairParams {

    @Schema(description = "Project ID", requiredMode = Schema.RequiredMode.REQUIRED)
    private String projectId;

    @Schema(description = "The duplicated custom fields to repair", requiredMode = Schema.RequiredMode.REQUIRED)
    private List<DuplicateFieldRef> duplicates;

    @Schema(description = "Whether to remove the subsequent declarations even when they differ from the first one. Applies to the duplicates which do not say it themselves", defaultValue = "false")
    private boolean removeDiffering;

}
