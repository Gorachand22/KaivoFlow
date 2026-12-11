# AI category: n8n mapped to KaivoFlow

Phase rule: read the n8n category, design the best version for a phone, improve what we have, remove what is not needed.
n8n 2.48 has about 125 AI nodes (`packages/@n8n/nodes-langchain/nodes`). Most are the same job for different vendors.

## Root steps (what a person places on the canvas)

| n8n | KaivoFlow | Decision |
|---|---|---|
| AI Agent | **AI Agent** (`ai.agent`) | Kept and improved: the model, memory, tools, skills and notes are now **forms**, not JSON. Memory is saved on the phone. Tools include a knowledge base search. Helper agents, skills, reasoning, cost limits and approvals stay. |
| Message an Agent | Agents tab + "Run one of my Flows" tool | A published agent is a Flow, so a Flow runs it through Sub-flow. A dedicated step is a later item. |
| Basic LLM Chain | **Basic LLM** (`ai.basic_chain`) | Kept. Fenced item data, checked JSON answer, backup model. |
| Information Extractor | **Information Extractor** (`ai.info_extractor`) | New. Rows of field, type, description and "must be found"; missing values stay empty instead of invented. Replaces the old `ai.extract`. |
| Text Classifier | **Text Classifier** (`ai.text_classifier`) | New. Up to 5 category rows with "when it applies", one or several per item, plus "other". Replaces the old `ai.classify`. |
| Sentiment Analysis | **Sentiment with AI** (`ai.sentiment`) | One branch per feeling, confidence and reason. |
| Summarization Chain | **Summarize with AI** (`ai.summarize`) | Styles (short, bullets, one line, detailed, own), long text summarised in parts then joined. |
| Question and Answer Chain | **Answer from my knowledge** (`ai.knowledge_answer`) | Answers only from saved documents, names sources, says "don't know" without a model call. Smarter search rewrites the question three ways (n8n's multi-query retriever). |
| Guardrails | **Guardrails** (`ai.guardrails`) | Runs offline: Aadhaar (Verhoeff), PAN, IFSC, UPI, cards (Luhn), phones, emails, leaked keys, prompt injection, links, banned words, length. Block or mask. |
| Evaluation | **Check an AI answer** (`ai.evaluate`) | Exact, contains, similarity, JSON fields on the phone; AI judge 1 to 5 with a reason. Passed and failed branches. |
| OpenAI / Anthropic / Gemini / Ollama (vendor nodes) | One provider picker in every AI step | Text: every AI step. Vendor extras became three steps: **Read an image with AI** (`ai.vision`: describe, OCR, bill to data), **Create an image with AI** (`ai.image_generate`), **Voice to text with AI** (`ai.transcribe`). Speech out uses the phone's own Speak step. |
| Databricks AI Agent | Not added | Enterprise data platform, not a phone use case. |

## Sub-nodes (in n8n they plug into an agent; here they are fields or steps)

| n8n group | KaivoFlow | Decision |
|---|---|---|
| Language Models (25) | Provider field: OpenAI-compatible (OpenAI, Groq, OpenRouter, DeepSeek, Mistral, xAI, LM Studio), Claude, Gemini, Ollama | One field, any vendor. **Backup model** in every AI step (n8n's Model Selector / fallback). |
| Memory (10 backends) | Phone database memory in the agent + **Chat memory** step | One backend: the phone. Window by person or chat, 30-day expiry, secrets removed. Spaces share memory between agents and Flows. |
| Vector Stores (25) | **Knowledge base** (`ai.knowledge`) | One store in the phone's database. Works offline by words; with an embedding key also by meaning (hybrid). Add, replace by id, search, remove, list. |
| Embeddings (13) | Embedding fields + **Text to embeddings** step | OpenAI-compatible, Gemini, Ollama. |
| Document Loaders (4) | Knowledge base "Add from a file" | PDF text, TXT, CSV, JSON, Markdown from any attachment. A scanned PDF goes through Read an image first. |
| Text Splitters (3) | **Split text into parts** + built into the knowledge base | Recursive, paragraphs, sentences, exact length, with overlap. |
| Retrievers (4) + Reranker | Built into search | Hybrid scoring and multi-query. Contextual compression and rerankers are not needed at phone scale. |
| Output Parsers (3) | "Answer format" field on Basic LLM, Agent, Vision; repair retry | The standalone parser step stays for checking JSON from webhooks (hidden sub-step). |
| Tools (10) | Any offerable Step is a tool | Calculator, code, HTTP, workflow, knowledge search, guardrails, calendar, contacts, SMS, notification and more. Read-only tools run alone; others ask. |
| MCP client / trigger | Settings, off by default | Kept off by default for safety. |
| Chat trigger | Agents tab chat; SMS and notification triggers | A public chat page is a later item. |

## Removed from the picker

`ai.chat`, `ai.extract`, `ai.classify`: no Claude support, no checked answers, labels typed as one comma line. Old Flows keep running.

## Later in this category
- Message an Agent step and a public Chat trigger page.
- Summary memory (long chats folded into a summary).
- On-device models (Gemini Nano / small local models) when the phone supports them.
