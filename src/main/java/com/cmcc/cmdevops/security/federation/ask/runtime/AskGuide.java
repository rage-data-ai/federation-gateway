package com.cmcc.cmdevops.security.federation.ask.runtime;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import com.cmcc.cmdevops.security.federation.ask.AskLabels;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.ConceptSummary;

/** 识别与问数无关的寒暄和能力询问，并给出可直接照着问的指引。 */
public final class AskGuide {

    private static final Pattern PUNCT = Pattern.compile("[\\s\\p{Punct}，。？?、；;：:！!（）()\\[\\]{}「」…~～]+");
    private static final Pattern SMALL_TALK = Pattern.compile(
            "^(你好|您好|嗨|哈喽|哈喽啊|hello|hi|hey|在吗|在不在|早上好|中午好|下午好|晚上好|晚安|"
                    + "谢谢|感谢|多谢|再见|拜拜|thanks|thankyou|bye)(啊|呀|呢|哦|哈|哇|啦)*$");
    private static final Pattern CAPABILITY = Pattern.compile(
            "^(你是谁|你是什么|你叫什么|你叫什么名字|你能做什么|你会什么|你能干什么|你能帮我什么|"
                    + "怎么用|如何使用|怎么提问|如何提问|帮助|help)$");
    private static final Pattern UNRELATED = Pattern.compile("天气|笑话|新闻|吃什么|几点了|现在几点");
    private static final Pattern DATA_INTENT = Pattern.compile(
            "多少|哪些|哪个|什么|几|统计|查询|查一下|列出|有没有|是否|排名|对比|趋势|"
                    + "失败|成功|数量|占比|汇总|分别|缺失|配置|启用|最近|近\\d+|howmany|count|list|which|what",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern STRONG_DATA = Pattern.compile(
            "多少|哪些|统计|查询|查一下|列出|有没有|数量|占比|汇总|howmany|count|list",
            Pattern.CASE_INSENSITIVE);

    private AskGuide() {
    }

    public static boolean offTopic(String question) {
        String text = normalize(question);
        if (text.isEmpty()) {
            return false;
        }
        return SMALL_TALK.matcher(text).matches()
                || CAPABILITY.matcher(text).matches()
                || UNRELATED.matcher(text).find() && !STRONG_DATA.matcher(text).find();
    }

    public static boolean looksLikeDataQuestion(String question) {
        String text = normalize(question);
        return !text.isEmpty() && DATA_INTENT.matcher(text).find();
    }

    public static String message(List<ConceptSummary> concepts) {
        StringBuilder text = new StringBuilder();
        text.append("我是智能问数助手，用来查询已经接入的业务数据。寒暄和与数据无关的问题不会去查库。");
        List<String> examples = examples(concepts);
        if (examples.isEmpty()) {
            text.append("\n当前本体里还没有可问的业务对象，请先配置本体后再提问。");
            return text.toString();
        }
        text.append("\n可以按当前本体这样问：");
        for (String example : examples) {
            text.append("\n- ").append(example);
        }
        return text.toString();
    }

    static List<String> examples(List<ConceptSummary> concepts) {
        if (concepts == null || concepts.isEmpty()) {
            return List.of();
        }
        List<String> names = concepts.stream()
                .sorted(Comparator.comparing((ConceptSummary concept) -> readable(concept.labelZh()) ? 0 : 1))
                .map(AskGuide::displayName)
                .filter(AskGuide::readable)
                .distinct()
                .limit(4)
                .toList();
        List<String> questions = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            questions.add(i % 2 == 0 ? names.get(i) + "有多少？" : names.get(i) + "有哪些？");
        }
        return questions;
    }

    private static String displayName(ConceptSummary concept) {
        String label = AskLabels.clean(concept.labelZh());
        if (label != null) {
            return label;
        }
        if (concept.aliases() != null) {
            for (String alias : concept.aliases()) {
                String readable = AskLabels.clean(alias);
                if (readable != null) {
                    return readable;
                }
            }
        }
        return null;
    }

    private static boolean readable(String value) {
        return AskLabels.readable(value);
    }

    static String normalize(String question) {
        if (question == null) {
            return "";
        }
        return PUNCT.matcher(question.strip().toLowerCase(Locale.ROOT)).replaceAll("");
    }
}
