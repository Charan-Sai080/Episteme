package com.episteme.indexer;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Reads the standard compiler goal's resolved configuration from Maven's effective reactor POM. */
final class MavenCompilerSettings {
    private MavenCompilerSettings() {}

    static Map<String, Settings> read(Path effectivePom) throws IOException {
        var factory = DocumentBuilderFactory.newInstance();
        try {
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            Element root = factory.newDocumentBuilder().parse(effectivePom.toFile()).getDocumentElement();
            List<Element> projects = "project".equals(root.getTagName()) ? List.of(root) : children(root, "project");
            var result = new HashMap<String, Settings>();
            for (Element project : projects) {
                String key = String.join(":", text(project, "groupId"), text(project, "artifactId"), text(project, "version"));
                if (result.putIfAbsent(key, compilerSettings(project)) != null) {
                    throw new IOException("Duplicate module in Maven effective POM: " + key);
                }
            }
            return result;
        } catch (ParserConfigurationException | SAXException failure) {
            throw new IOException("Cannot read Maven effective compiler settings", failure);
        }
    }

    private static Settings compilerSettings(Element project) {
        Element build = child(project, "build");
        Element plugins = child(build, "plugins");
        String sourceDirectory = text(build, "sourceDirectory");
        for (Element plugin : children(plugins, "plugin")) {
            if (!"maven-compiler-plugin".equals(text(plugin, "artifactId"))) {
                continue;
            }
            Element pluginConfig = child(plugin, "configuration");
            Element executionConfig = null;
            for (Element execution : children(child(plugin, "executions"), "execution")) {
                if ("default-compile".equals(text(execution, "id"))) {
                    executionConfig = child(execution, "configuration");
                }
            }
            return new Settings(value(executionConfig, pluginConfig, "release"),
                    value(executionConfig, pluginConfig, "source"),
                    value(executionConfig, pluginConfig, "encoding"), sourceDirectory);
        }
        return new Settings("", "", "", sourceDirectory);
    }

    private static String value(Element execution, Element plugin, String key) {
        String configured = text(execution, key);
        return configured.isEmpty() ? text(plugin, key) : configured;
    }

    private static String text(Element owner, String name) {
        Element value = child(owner, name);
        return value == null ? "" : value.getTextContent().strip();
    }

    private static Element child(Element owner, String name) {
        for (Node node = owner == null ? null : owner.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && name.equals(element.getTagName())) {
                return element;
            }
        }
        return null;
    }

    private static List<Element> children(Element owner, String name) {
        List<Element> result = new ArrayList<>();
        for (Node node = owner == null ? null : owner.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && name.equals(element.getTagName())) {
                result.add(element);
            }
        }
        return result;
    }

    record Settings(String release, String source, String encoding, String sourceDirectory) {}
}
