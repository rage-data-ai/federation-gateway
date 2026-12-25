package com.cmcc.cmdevops.security.federation.ask;

import java.util.List;

import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Attribute;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;

/** 问数界面只展示中文业务名，不把表名或库表路径给提问的人看。 */
public final class AskLabels {

    private AskLabels() {
    }

    public static String concept(Concept concept, List<Attribute> attributes) {
        if (concept == null) {
            return null;
        }
        return concept(
                concept.labelZh(),
                concept.aliases(),
                concept.comment(),
                attributeLabels(concept, attributes));
    }

    public static String concept(String labelZh, List<String> aliases, String comment, List<String> attributeLabels) {
        String label = clean(labelZh);
        if (label != null) {
            return label;
        }
        if (aliases != null) {
            for (String alias : aliases) {
                String readable = clean(alias);
                if (readable != null) {
                    return readable;
                }
            }
        }
        String fromAttribute = fromAttributeLabels(attributeLabels);
        if (fromAttribute != null) {
            return fromAttribute;
        }
        return clean(comment);
    }

    public static String displayOrFallback(String label, String fallback) {
        String cleaned = clean(label);
        if (cleaned != null) {
            return cleaned;
        }
        cleaned = clean(fallback);
        return cleaned != null ? cleaned : "业务对象";
    }

    public static String clean(String value) {
        if (value == null || value.isBlank() || value.contains("/")) {
            return null;
        }
        String text = value.strip();
        int cut = indexOfCut(text);
        if (cut > 0) {
            text = text.substring(0, cut).strip();
        }
        text = stripLeadingAscii(text);
        return readable(text) ? text : null;
    }

    public static boolean readable(String value) {
        if (value == null || value.isBlank() || value.contains("/")) {
            return false;
        }
        return value.codePoints().anyMatch(ch -> Character.UnicodeScript.of(ch) == Character.UnicodeScript.HAN);
    }

    private static List<String> attributeLabels(Concept concept, List<Attribute> attributes) {
        if (attributes == null) {
            return List.of();
        }
        return attributes.stream()
                .filter(attribute -> belongsTo(concept, attribute))
                .map(Attribute::labelZh)
                .toList();
    }

    private static String fromAttributeLabels(List<String> labels) {
        if (labels == null) {
            return null;
        }
        String named = null;
        for (String raw : labels) {
            String label = clean(raw);
            if (label == null) {
                continue;
            }
            if (label.endsWith("名称") && label.length() > 2) {
                String object = label.substring(0, label.length() - 2);
                if (readable(object) && (named == null || object.length() < named.length())) {
                    named = object;
                }
            }
        }
        return named;
    }

    private static boolean belongsTo(Concept concept, Attribute attribute) {
        String domain = attribute.domain();
        if (domain == null) {
            return false;
        }
        return domain.equals(concept.iri()) || domain.equals(concept.name()) || domain.endsWith("#" + concept.name());
    }

    private static String stripLeadingAscii(String text) {
        int index = 0;
        while (index < text.length()) {
            char ch = text.charAt(index);
            if (ch > 127 || Character.UnicodeScript.of(ch) == Character.UnicodeScript.HAN) {
                break;
            }
            index++;
        }
        String rest = text.substring(index).strip();
        return readable(rest) ? rest : text;
    }

    private static int indexOfCut(String text) {
        int cut = -1;
        for (char token : new char[] {'：', ':', '，', ',', '（', '('}) {
            int at = text.indexOf(token);
            if (at > 0 && (cut < 0 || at < cut)) {
                cut = at;
            }
        }
        return cut;
    }
}
