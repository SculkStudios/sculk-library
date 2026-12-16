package studio.sculk.maven;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.apache.maven.model.Plugin;
import org.apache.maven.model.PluginExecution;
import org.apache.maven.project.MavenProject;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import studio.sculk.annotation.SculkInternal;
import studio.sculk.tooling.TestFakes;
import studio.sculk.tooling.doctor.Relocation;

/**
 * The maven-shade-plugin configuration Sculk asks for, written as POM XML, and the relocations a POM's
 * maven-shade-plugin actually declares. Sculk does not shade; it states the rules and checks the result.
 */
@SculkInternal
public final class ShadeConfiguration {
    /** The maven-shade-plugin release the printed configuration is written for. */
    public static final String SHADE_VERSION = "3.6.2";

    private static final String SHADE_KEY = "org.apache.maven.plugins:maven-shade-plugin";

    private ShadeConfiguration() {
    }

    /**
     * The {@code <plugin>} element to paste into a POM: shade only {@code includes} when non-empty (the
     * library loader brings the rest), relocate by {@code relocations} keeping {@code ownPackage} in place,
     * merge service files, keep every library's licence text, drop signatures that no longer match the shaded jar
     * and leave out Sculk's test fakes.
     */
    public static String pluginXml(List<String> includes, List<Relocation> relocations, String ownPackage) {
        StringBuilder xml = new StringBuilder();
        xml.append("<plugin>\n");
        xml.append("  <groupId>org.apache.maven.plugins</groupId>\n");
        xml.append("  <artifactId>maven-shade-plugin</artifactId>\n");
        xml.append("  <version>").append(SHADE_VERSION).append("</version>\n");
        xml.append("  <executions>\n");
        xml.append("    <execution>\n");
        xml.append("      <phase>package</phase>\n");
        xml.append("      <goals>\n");
        xml.append("        <goal>shade</goal>\n");
        xml.append("      </goals>\n");
        xml.append("      <configuration>\n");
        xml.append("        <createDependencyReducedPom>false</createDependencyReducedPom>\n");
        if (!includes.isEmpty()) {
            xml.append("        <artifactSet>\n");
            xml.append("          <includes>\n");
            includes.forEach(include -> xml.append("            <include>").append(escape(include)).append("</include>\n"));
            xml.append("          </includes>\n");
            xml.append("        </artifactSet>\n");
        }
        if (!relocations.isEmpty()) {
            xml.append("        <relocations>\n");
            for (Relocation relocation : relocations) {
                xml.append("          <relocation>\n");
                xml.append("            <pattern>").append(escape(relocation.getFrom())).append("</pattern>\n");
                xml.append("            <shadedPattern>").append(escape(relocation.getTo())).append("</shadedPattern>\n");
                if (!ownPackage.isEmpty()) {
                    xml.append("            <excludes>\n");
                    xml.append("              <exclude>").append(escape(ownPackage)).append(".**</exclude>\n");
                    xml.append("            </excludes>\n");
                }
                xml.append("          </relocation>\n");
            }
            xml.append("        </relocations>\n");
        }
        xml.append("        <transformers>\n");
        xml.append("          <transformer implementation=\"org.apache.maven.plugins.shade.resource.ServicesResourceTransformer\"/>\n");
        // Without these maven-shade-plugin keeps the first library's text and drops the others'.
        for (String licence : List.of("META-INF/LICENSE", "META-INF/LICENSE.txt", "META-INF/NOTICE", "META-INF/NOTICE.txt")) {
            xml.append("          <transformer implementation=\"org.apache.maven.plugins.shade.resource.AppendingTransformer\">\n");
            xml.append("            <resource>").append(licence).append("</resource>\n");
            xml.append("          </transformer>\n");
        }
        xml.append("        </transformers>\n");
        xml.append("        <filters>\n");
        xml.append("          <filter>\n");
        xml.append("            <artifact>*:*</artifact>\n");
        xml.append("            <excludes>\n");
        for (String signature : List.of("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")) {
            xml.append("              <exclude>").append(signature).append("</exclude>\n");
        }
        xml.append("            </excludes>\n");
        xml.append("          </filter>\n");
        xml.append("          <!-- Sculk's fakes for your tests. Remove this filter if the plugin itself uses one. -->\n");
        xml.append("          <filter>\n");
        xml.append("            <artifact>studio.sculk:*</artifact>\n");
        xml.append("            <excludes>\n");
        xml.append("              <exclude>").append(TestFakes.PATTERN).append("</exclude>\n");
        xml.append("            </excludes>\n");
        xml.append("          </filter>\n");
        xml.append("        </filters>\n");
        xml.append("      </configuration>\n");
        xml.append("    </execution>\n");
        xml.append("  </executions>\n");
        xml.append("</plugin>\n");
        return xml.toString();
    }

    /** The relocations declared by the project's maven-shade-plugin, in its own and its executions' configuration. */
    public static List<Relocation> declaredRelocations(MavenProject project) {
        Plugin shade = project.getBuild() == null ? null : project.getBuild().getPluginsAsMap().get(SHADE_KEY);
        if (shade == null) {
            return List.of();
        }
        List<Object> configurations = new ArrayList<>();
        configurations.add(shade.getConfiguration());
        for (PluginExecution execution : shade.getExecutions()) {
            configurations.add(execution.getConfiguration());
        }
        List<Relocation> relocations = new ArrayList<>();
        configurations.stream().filter(Objects::nonNull).forEach(configuration -> relocations.addAll(relocations(configuration.toString())));
        return relocations.stream().distinct().toList();
    }

    // Maven 3 and 4 hand over the configuration as different DOM classes; both print themselves as XML.
    static List<Relocation> relocations(String configurationXml) {
        Element root = parse(configurationXml);
        List<Relocation> relocations = new ArrayList<>();
        for (Element list : children(root, "relocations")) {
            for (Element relocation : children(list, "relocation")) {
                String pattern = text(relocation, "pattern");
                String shadedPattern = text(relocation, "shadedPattern");
                if (pattern != null && shadedPattern != null) {
                    relocations.add(new Relocation(pattern, shadedPattern));
                }
            }
        }
        return relocations;
    }

    private static Element parse(String xml) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setExpandEntityReferences(false);
            return factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml))).getDocumentElement();
        } catch (ParserConfigurationException | SAXException | IOException exception) {
            throw new IllegalStateException("maven-shade-plugin's configuration is not XML: " + xml, exception);
        }
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> found = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && name.equals(element.getTagName())) {
                found.add(element);
            }
        }
        return found;
    }

    private static String text(Element parent, String name) {
        List<Element> found = children(parent, name);
        return found.isEmpty() ? null : found.get(0).getTextContent().trim();
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
