package ch.sbb.polarion.extension.xml_repair.service.model;

/**
 * Where a document lives: its space and its name, which together address it within a project.
 */
public record DocumentLocation(String space, String name) {
}
