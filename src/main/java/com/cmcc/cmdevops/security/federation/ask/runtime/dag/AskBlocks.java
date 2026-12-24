package com.cmcc.cmdevops.security.federation.ask.runtime.dag;

import java.util.List;

import com.cmcc.cmdevops.security.federation.ask.knowledge.AskKnowledgeService;
import com.cmcc.cmdevops.security.federation.ask.runtime.dag.DifyIo.InputParam;
import com.cmcc.cmdevops.security.federation.ask.runtime.dag.DifyIo.NodeSpec;
import com.cmcc.cmdevops.security.federation.ask.runtime.dag.DifyIo.OutputParam;

/** 业务块的参数契约，同时用于变量解析、SSE 展示和历史回放。 */
final class AskBlocks {

    private AskBlocks() {
    }

    static final NodeSpec KNOWLEDGE = spec("knowledge", "tool", "知识库", "search_knowledge",
            List.of(
                    InputParam.from("query", "string", "sys", "question"),
                    InputParam.constant("topK", "number", AskKnowledgeService.DEFAULT_TOP_K)),
            List.of(
                    out("hitCount", "number"), out("bestScore", "number"), out("shortCircuit", "boolean"),
                    out("hits", "array"), out("knowledgeId", "number"), out("answer", "string"),
                    out("sql", "string"), out("fewShotExamples", "array"), out("outcome", "string")));

    static final NodeSpec ONTOLOGY_ALIGN = spec("ontology_align", "tool", "本体对齐", "align_business_context",
            List.of(
                    InputParam.from("question", "string", "sys", "question"),
                    InputParam.from("selectedEntities", "array", "sys", "selectedEntities")),
            List.of(
                    out("context", "object"), out("status", "string"), out("confidence", "number"),
                    out("concepts", "array"), out("seed", "string"), out("hits", "array"),
                    out("outcome", "string")));

    static final NodeSpec CHECK_ANSWERABILITY = spec("check_answerability", "tool", "可答性检查", "check_answerability",
            List.of(
                    InputParam.from("context", "object", "ontology_align", "context"),
                    InputParam.from("confirmedDefinitions", "array", "sys", "confirmedDefinitions")),
            List.of(
                    out("answerability", "object"), out("answerable", "boolean"), out("coverage", "number"),
                    out("suggestion", "string"), out("gaps", "array"),
                    out("definitions", "array"), out("outcome", "string")));

    static final NodeSpec RESOLVE_CONCEPT_TABLES = spec("resolve_concept_tables", "tool", "概念表映射", "resolve_concept_tables",
            List.of(InputParam.from("context", "object", "ontology_align", "context")),
            List.of(
                    out("conceptTables", "object"), out("conceptTableDerivation", "array"),
                    out("howConceptTables", "string"), out("mappedCount", "number"), out("outcome", "string")));

    static final NodeSpec TBOX_SPARQL = spec("tbox_sparql", "tool", "TBox邻域SPARQL", "query_class_neighborhood",
            List.of(InputParam.from("className", "string", "ontology_align", "seed")),
            List.of(
                    out("className", "string"), out("sparql", "string"), out("rows", "array"),
                    out("rowCount", "number"), out("relations", "array"), out("attributes", "array"),
                    out("outcome", "string")));

    static final NodeSpec SQL_SCOPE = spec("sql_scope", "tool", "映射表抽取", "build_sql_scope",
            List.of(
                    InputParam.from("context", "object", "ontology_align", "context"),
                    InputParam.from("conceptTables", "object", "resolve_concept_tables", "conceptTables")),
            List.of(
                    out("scope", "object"), out("tables", "array"), out("largeTables", "object"),
                    out("tableCount", "number"), out("conceptTables", "object"), out("outcome", "string")));

    static final NodeSpec METADATA = spec("metadata", "tool", "元数据核对", "verify_ask_metadata",
            List.of(
                    InputParam.from("context", "object", "ontology_align", "context"),
                    InputParam.from("tables", "array", "sql_scope", "tables")),
            List.of(
                    out("report", "object"), out("tables", "array"), out("issues", "array"),
                    out("recovery", "boolean"), out("outcome", "string")));

    static final NodeSpec INSIGHT = spec("insight", "llm", "DataInsight", "ask_insight",
            List.of(
                    InputParam.from("query", "string", "sys", "question"),
                    InputParam.from("context", "object", "ontology_align", "context"),
                    InputParam.from("scope", "object", "sql_scope", "scope"),
                    InputParam.from("metadata", "object", "metadata", "report"),
                    InputParam.from("fewShotExamples", "array", "knowledge", "fewShotExamples")),
            List.of(
                    out("answer", "string"), out("partial", "boolean"), out("rowCount", "number"),
                    out("columns", "array"), out("concepts", "array"), out("outcome", "string")));

    private static NodeSpec spec(
            String id,
            String type,
            String title,
            String tool,
            List<InputParam> inputs,
            List<OutputParam> outputs) {
        return new NodeSpec(id, type, title, tool, inputs, outputs);
    }

    private static OutputParam out(String name, String type) {
        return new OutputParam(name, type);
    }
}
