package com.cmcc.cmdevops.security.federation.ask.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.ask.OntologyTools.ConceptSummary;

class AskGuideTest {

    @Test
    void greetingsAndCapabilityQuestionsAreOffTopic() {
        assertTrue(AskGuide.offTopic("你好"));
        assertTrue(AskGuide.offTopic("您好！"));
        assertTrue(AskGuide.offTopic("hello"));
        assertTrue(AskGuide.offTopic("你能做什么？"));
        assertTrue(AskGuide.offTopic("今天天气怎么样"));
        assertFalse(AskGuide.offTopic("你好，解析规则有多少条？"));
        assertFalse(AskGuide.offTopic("哪些已启用的日志对象还没有配置任何解析规则？"));
    }

    @Test
    void dataQuestionsKeepQueryIntent() {
        assertTrue(AskGuide.looksLikeDataQuestion("解析规则有多少条"));
        assertFalse(AskGuide.looksLikeDataQuestion("你好"));
        assertFalse(AskGuide.looksLikeDataQuestion("随便聊聊"));
    }

    @Test
    void guidanceTellsTheUserHowToAsk() {
        String text = AskGuide.message(List.of(
                new ConceptSummary("mysql81/tsoc/dept_type", "", List.of(), "mysql81.tsoc.dept_type"),
                new ConceptSummary("ParserGroup", "解析器组信息", List.of(), "mysql81.tsoc.parser_group")));
        assertTrue(text.contains("智能问数"));
        assertTrue(text.contains("解析器组信息有多少？"));
        assertFalse(text.contains("dept_type"));
        assertFalse(text.contains("mysql81/tsoc/dept_type"));
        assertFalse(text.contains("哪些已启用的日志对象还没有配置解析规则？"));
        assertTrue(AskGuide.message(List.of()).contains("当前本体里还没有可问的业务对象"));
    }
}
