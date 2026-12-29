package ch.sbb.polarion.extension.xml_repair.repairers;

import ch.sbb.polarion.extension.xml_repair.service.model.duplicates.DeclarationDifference;
import ch.sbb.polarion.extension.xml_repair.service.model.duplicates.CustomFieldDuplicate;
import ch.sbb.polarion.extension.xml_repair.service.model.duplicates.CustomFieldDuplicateRepairResult;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CustomFieldDuplicatesRepairerTest {

    private static final String LOCATION = "/elibrary/.polarion/tracker/fields/requirement-custom-fields.xml";

    private static final String HEADER = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"no\"?>\n";

    private static final String TARGET_VERSION = "<field description=\"Target release\" id=\"targetVersion\" name=\"Target Version\" type=\"enum:@plan\"/>";
    private static final String REQ_TYPE = "<field id=\"reqType\" name=\"Requirement Type\" required=\"true\" type=\"enum:reqtype\"/>";
    private static final String REQ_TYPE_OTHER = "<field id=\"reqType\" name=\"Req Type\" type=\"string\"/>";

    private final CustomFieldDuplicatesRepairer repairer = new CustomFieldDuplicatesRepairer();

    private static String file(String... fields) {
        StringBuilder xml = new StringBuilder(HEADER).append("<fields>\n");
        for (String field : fields) {
            xml.append("    ").append(field).append("\n");
        }
        return xml.append("</fields>\n").toString();
    }

    @Test
    void testDisplayNameAndDescription() {
        assertEquals("Custom field duplicates", repairer.getDisplayName());
        assertNotNull(repairer.getDescription());
    }

    @Test
    void testNoDuplicates() {
        assertTrue(repairer.scan(LOCATION, file(TARGET_VERSION, REQ_TYPE)).isEmpty());
        assertTrue(repairer.scan(LOCATION, HEADER + "<fields/>").isEmpty());
    }

    @Test
    void testFileWithAnotherRootDeclaresNothing() {
        assertTrue(repairer.scan(LOCATION, "<other>" + TARGET_VERSION + TARGET_VERSION + "</other>").isEmpty());
    }

    @Test
    void testFieldsWithoutIdAndNestedFieldsAreNotCompared() {
        String xml = HEADER + "<fields>\n"
                + "    <field name=\"a\" type=\"string\"/>\n"
                + "    <field name=\"a\" type=\"string\"/>\n"
                + "    <group><field id=\"targetVersion\"/></group>\n"
                + "    " + TARGET_VERSION + "\n"
                + "</fields>";
        assertTrue(repairer.scan(LOCATION, xml).isEmpty());
    }

    @Test
    void testIdenticalDuplicateIsReported() {
        List<CustomFieldDuplicate> duplicates = repairer.scan(LOCATION, file(TARGET_VERSION, REQ_TYPE, TARGET_VERSION));

        assertEquals(1, duplicates.size());
        CustomFieldDuplicate duplicate = duplicates.get(0);
        assertEquals(LOCATION, duplicate.location());
        assertEquals("targetVersion", duplicate.fieldId());
        assertTrue(duplicate.identical());
        assertTrue(duplicate.differences().isEmpty());
        assertEquals(2, duplicate.declarations().size());
        assertEquals(1, duplicate.declarations().get(0).position());
        assertEquals(3, duplicate.declarations().get(0).line());
        assertEquals(3, duplicate.declarations().get(1).position());
        assertEquals(5, duplicate.declarations().get(1).line());
        assertEquals(TARGET_VERSION, duplicate.declarations().get(1).xml());
        assertEquals("Target Version", duplicate.declarations().get(1).attributes().get("name"));
        assertTrue(duplicate.declarations().get(1).sameAsFirst());
    }

    @Test
    void testSameDeclarationWrittenDifferentlyIsIdentical() {
        String reordered = "<field type='enum:@plan'   name=\"Target Version\" id=\"targetVersion\" description=\"Target release\"></field>";

        List<CustomFieldDuplicate> duplicates = repairer.scan(LOCATION, file(TARGET_VERSION, reordered));

        assertEquals(1, duplicates.size());
        assertTrue(duplicates.get(0).identical());
    }

    @Test
    void testDifferencesAreReportedPerAttribute() {
        List<CustomFieldDuplicate> duplicates = repairer.scan(LOCATION, file(REQ_TYPE, TARGET_VERSION, REQ_TYPE_OTHER));

        assertEquals(1, duplicates.size());
        CustomFieldDuplicate duplicate = duplicates.get(0);
        assertEquals("reqType", duplicate.fieldId());
        assertFalse(duplicate.identical());
        assertFalse(duplicate.declarations().get(1).sameAsFirst());
        assertEquals(List.of(
                new DeclarationDifference("name", List.of("Requirement Type", "Req Type")),
                new DeclarationDifference("required", Arrays.asList("true", null)),
                new DeclarationDifference("type", List.of("enum:reqtype", "string"))
        ), duplicate.differences());
    }

    @Test
    void testDifferenceInNestedContentIsReported() {
        String withParameter = "<field id=\"calc\" name=\"Calc\" type=\"string\">\n        <parameter name=\"a\" value=\"1\"/>\n    </field>";
        String withOtherParameter = "<field id=\"calc\" name=\"Calc\" type=\"string\"><parameter name=\"a\" value=\"2\"/></field>";
        String withoutParameter = "<field id=\"calc\" name=\"Calc\" type=\"string\"/>";

        List<CustomFieldDuplicate> duplicates = repairer.scan(LOCATION, file(withParameter, withOtherParameter, withoutParameter));

        assertEquals(1, duplicates.size());
        assertEquals(List.of(new DeclarationDifference(DeclarationDifference.NESTED_CONTENT,
                Arrays.asList("<parameter name=\"a\" value=\"1\"/>", "<parameter name=\"a\" value=\"2\"/>", null))), duplicates.get(0).differences());
        assertEquals(2, duplicates.get(0).declarations().get(1).position());
        assertEquals(6, duplicates.get(0).declarations().get(1).line());
    }

    @Test
    void testOnlyDeclarationsEqualToTheFirstAreMarkedSame() {
        List<CustomFieldDuplicate> duplicates = repairer.scan(LOCATION, file(REQ_TYPE, REQ_TYPE_OTHER, REQ_TYPE));

        assertFalse(duplicates.get(0).identical());
        assertFalse(duplicates.get(0).declarations().get(1).sameAsFirst());
        assertTrue(duplicates.get(0).declarations().get(2).sameAsFirst());
    }

    @Test
    void testNotWellFormedFileIsRefused() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> repairer.scan(LOCATION, "<fields><field id=\"a\"></fields>"));
        assertTrue(e.getMessage().startsWith("The file is not well-formed XML"));
    }

    @Test
    void testExternalEntitiesAreNotResolved() {
        String xml = "<!DOCTYPE fields [<!ENTITY ext SYSTEM \"file:///etc/passwd\">]>\n<fields><field id=\"a\" name=\"&ext;\"/></fields>";
        assertThrows(IllegalArgumentException.class, () -> repairer.scan(LOCATION, xml));
    }

    @Test
    void testRepairRemovesIdenticalDeclarationWithItsLine() {
        String xml = file(TARGET_VERSION, REQ_TYPE, TARGET_VERSION);

        CustomFieldDuplicatesRepairer.Outcome outcome = repairer.repair(LOCATION, xml, List.of("targetVersion"), false);

        assertEquals(file(TARGET_VERSION, REQ_TYPE), outcome.xml());
        assertTrue(outcome.changed(xml));
        assertEquals(List.of(new CustomFieldDuplicateRepairResult(LOCATION, "targetVersion", true, 1, 0, null)), outcome.results());
        assertTrue(repairer.scan(LOCATION, outcome.xml()).isEmpty());
    }

    @Test
    void testRepairKeepsDifferingDeclarationByDefault() {
        String xml = file(REQ_TYPE, REQ_TYPE_OTHER);

        CustomFieldDuplicatesRepairer.Outcome outcome = repairer.repair(LOCATION, xml, List.of("reqType"), false);

        assertEquals(xml, outcome.xml());
        assertFalse(outcome.changed(xml));
        CustomFieldDuplicateRepairResult result = outcome.results().get(0);
        assertFalse(result.success());
        assertEquals(0, result.removed());
        assertEquals(1, result.kept());
        assertEquals("1 subsequent declaration differs from the first one and was kept.", result.message());
    }

    @Test
    void testRepairRemovesTheSameAndKeepsTheDiffering() {
        String xml = file(REQ_TYPE, REQ_TYPE_OTHER, REQ_TYPE, REQ_TYPE_OTHER);

        CustomFieldDuplicatesRepairer.Outcome outcome = repairer.repair(LOCATION, xml, List.of("reqType"), false);

        assertEquals(file(REQ_TYPE, REQ_TYPE_OTHER, REQ_TYPE_OTHER), outcome.xml());
        CustomFieldDuplicateRepairResult result = outcome.results().get(0);
        assertFalse(result.success());
        assertEquals(1, result.removed());
        assertEquals(2, result.kept());
        assertEquals("2 subsequent declarations differ from the first one and were kept.", result.message());
    }

    @Test
    void testRepairKeepsTheLastDeclarationInEffect() {
        String xml = file(REQ_TYPE, REQ_TYPE, REQ_TYPE_OTHER, REQ_TYPE);

        CustomFieldDuplicatesRepairer.Outcome outcome = repairer.repair(LOCATION, xml, List.of("reqType"), false);

        // Polarion applies the last one: without it the differing one would define the field
        assertEquals(file(REQ_TYPE, REQ_TYPE_OTHER, REQ_TYPE), outcome.xml());
        assertEquals(List.of(new CustomFieldDuplicateRepairResult(LOCATION, "reqType", false, 1, 2,
                "1 subsequent declaration differs from the first one and was kept. The last declaration was kept too, it is the one Polarion applies.")), outcome.results());
    }

    @Test
    void testDeclarationsAreNotComparedByTheirPrintedForm() {
        String xml = file("<field id=\"a\" name=\"A, type=string\"/>", "<field id=\"a\" name=\"A\" type=\"string\"/>");

        assertFalse(repairer.scan(LOCATION, xml).get(0).declarations().get(1).sameAsFirst());
        assertEquals(xml, repairer.repair(LOCATION, xml, List.of("a"), false).xml());
    }

    @Test
    void testNestedTextIsCompared() {
        String xml = file("<field id=\"a\">x<b/>y</field>", "<field id=\"a\"> x <b/><![CDATA[y]]></field>", "<field id=\"a\">x<b/>z</field>");

        CustomFieldDuplicate duplicate = repairer.scan(LOCATION, xml).get(0);

        assertTrue(duplicate.declarations().get(1).sameAsFirst());
        assertFalse(duplicate.declarations().get(2).sameAsFirst());
    }

    @Test
    void testByteOrderMarkIsKept() {
        String xml = "\uFEFF" + file(TARGET_VERSION, TARGET_VERSION);

        assertEquals(1, repairer.scan(LOCATION, xml).size());
        assertEquals("\uFEFF" + file(TARGET_VERSION), repairer.repair(LOCATION, xml, List.of("targetVersion"), false).xml());
    }

    @Test
    void testRepairRemovesDifferingDeclarationsWhenAsked() {
        String xml = file(REQ_TYPE, TARGET_VERSION, REQ_TYPE_OTHER, REQ_TYPE);

        CustomFieldDuplicatesRepairer.Outcome outcome = repairer.repair(LOCATION, xml, List.of("reqType"), true);

        assertEquals(file(REQ_TYPE, TARGET_VERSION), outcome.xml());
        assertEquals(List.of(new CustomFieldDuplicateRepairResult(LOCATION, "reqType", true, 2, 0, null)), outcome.results());
    }

    @Test
    void testRepairTouchesOnlyTheRequestedFields() {
        String xml = file(TARGET_VERSION, REQ_TYPE, TARGET_VERSION, REQ_TYPE);

        CustomFieldDuplicatesRepairer.Outcome outcome = repairer.repair(LOCATION, xml, List.of("reqType", "reqType"), false);

        assertEquals(file(TARGET_VERSION, REQ_TYPE, TARGET_VERSION), outcome.xml());
        assertEquals(1, outcome.results().size());
    }

    @Test
    void testRepairOfFieldWhichIsNotDuplicatedAnymore() {
        String xml = file(TARGET_VERSION, REQ_TYPE);

        CustomFieldDuplicatesRepairer.Outcome outcome = repairer.repair(LOCATION, xml, List.of("targetVersion", "unknown"), false);

        assertEquals(xml, outcome.xml());
        assertEquals(2, outcome.results().size());
        outcome.results().forEach(result -> {
            assertFalse(result.success());
            assertEquals("Issue does not exist anymore, possibly it was already fixed.", result.message());
        });
    }

    @Test
    void testRepairLeavesTheRestOfTheFileUntouched() {
        String xml = """
                <?xml version='1.0' encoding='UTF-8'?>\r
                <!-- <field id="a"/> is only mentioned here -->\r
                <fields>\r
                \t<field   id="a"\r
                \t\tname="A &gt; B" type="string" />\r
                \t<![CDATA[ <field id="a"/> ]]>\r
                \t<field id="b" name="B" type="string"><parameter name="x" value="a>b"/></field>\r
                \t<field name='A &gt; B' id='a' type='string'></field>\r
                \t<field id="b" name="B" type="string">\r
                \t\t<parameter name="x" value="a>b"/>\r
                \t</field> <!-- trailing -->\r
                </fields>\r
                """;
        String expected = """
                <?xml version='1.0' encoding='UTF-8'?>\r
                <!-- <field id="a"/> is only mentioned here -->\r
                <fields>\r
                \t<field   id="a"\r
                \t\tname="A &gt; B" type="string" />\r
                \t<![CDATA[ <field id="a"/> ]]>\r
                \t<field id="b" name="B" type="string"><parameter name="x" value="a>b"/></field>\r
                \t <!-- trailing -->\r
                </fields>\r
                """;

        CustomFieldDuplicatesRepairer.Outcome outcome = repairer.repair(LOCATION, xml, List.of("a", "b"), false);

        assertEquals(expected, outcome.xml());
        assertTrue(outcome.results().stream().allMatch(CustomFieldDuplicateRepairResult::success));
    }

    @Test
    void testRepairOfDeclarationsOnOneLine() {
        String xml = "<fields>" + TARGET_VERSION + TARGET_VERSION + "</fields>";

        CustomFieldDuplicatesRepairer.Outcome outcome = repairer.repair(LOCATION, xml, List.of("targetVersion"), false);

        assertEquals("<fields>" + TARGET_VERSION + "</fields>", outcome.xml());
    }

    @Test
    void testRepairWithLoneCarriageReturns() {
        String xml = "<fields>\r" + TARGET_VERSION + "\r\n\r" + TARGET_VERSION + "\r</fields>";

        CustomFieldDuplicatesRepairer.Outcome outcome = repairer.repair(LOCATION, xml, List.of("targetVersion"), false);

        assertEquals("<fields>\r" + TARGET_VERSION + "\r\n\r\r</fields>", outcome.xml());
    }

    @Test
    void testRepairWithDoctype() {
        String xml = "<!DOCTYPE fields [<!ELEMENT fields (field*)>]>\n<fields>\n" + TARGET_VERSION + "\n" + TARGET_VERSION + "\n</fields>";

        CustomFieldDuplicatesRepairer.Outcome outcome = repairer.repair(LOCATION, xml, List.of("targetVersion"), false);

        assertEquals("<!DOCTYPE fields [<!ELEMENT fields (field*)>]>\n<fields>\n" + TARGET_VERSION + "\n</fields>", outcome.xml());
        assertNull(outcome.results().get(0).message());
    }

}
