import json
import logging
from pathlib import Path

from langchain_core.callbacks import CallbackManagerForRetrieverRun
from langchain_core.documents import Document
from langchain_core.output_parsers import StrOutputParser
from langchain_core.prompts import ChatPromptTemplate
from langchain_core.retrievers import BaseRetriever
from langchain_openai import ChatOpenAI
from openai import OpenAIError

from .schemas import PolicySource

logger = logging.getLogger(__name__)


class PolicyRetriever(BaseRetriever):
    clauses: list[Document]

    def _get_relevant_documents(
        self, query: str, *, run_manager: CallbackManagerForRetrieverRun,
    ) -> list[Document]:
        # 条款数量很少，按主题和关键词检索，规则原文与引用均来自本地文档。
        topic, _, question = query.partition("\n")
        matched = [doc for doc in self.clauses if doc.metadata["topic"] == topic]
        ranked = sorted(
            (
                (sum(word in question for word in doc.metadata["keywords"]), doc)
                for doc in matched
            ),
            key=lambda item: item[0],
            reverse=True,
        )
        if not ranked or ranked[0][0] == 0:
            return []
        return [doc for _, doc in ranked[:2]]


class PolicyKnowledge:
    def __init__(self, model: ChatOpenAI | None):
        records = json.loads(Path(__file__).with_name("policies.json").read_text(encoding="utf-8"))
        self.retriever = PolicyRetriever(clauses=[
            Document(page_content=row["text"], metadata={
                "id": row["id"], "title": row["title"], "topic": row["topic"], "keywords": row["keywords"],
            }) for row in records
        ])
        prompt = ChatPromptTemplate.from_messages([
            ("system", "你是洗护平台客服。仅根据以下条款简明回答。"
             "条款不能回答时说明信息不足，不补充推测，不声称操作已完成，不编造来源。\n{clauses}"),
            ("human", "{question}"),
        ])
        self.answer_chain = prompt | model | StrOutputParser() if model is not None else None

    async def retrieve_sources(self, topic: str, question: str) -> list[PolicySource]:
        docs = await self.retriever.ainvoke(f"{topic}\n{question}")
        return [
            PolicySource(id=doc.metadata["id"], title=doc.metadata["title"], text=doc.page_content)
            for doc in docs
        ]

    async def answer(self, topic: str, question: str) -> tuple[str, list[PolicySource]]:
        sources = await self.retrieve_sources(topic, question)
        excerpts = "\n".join(source.text for source in sources)
        if sources and self.answer_chain is not None:
            try:
                reply = await self.answer_chain.ainvoke({"clauses": excerpts, "question": question})
                if reply.strip():
                    return reply, sources
            except (OpenAIError, ValueError, TypeError, KeyError, IndexError) as exc:
                logger.warning("Policy model unavailable (%s); returning source text.", type(exc).__name__)
        return excerpts or "没有查到相关规则，请联系门店确认。", sources
