from __future__ import annotations

import hashlib
import logging
import uuid

from fastapi.testclient import TestClient
from sqlalchemy import select

from app.factory import create_app
from app.models.entities import KnowledgeChunk, KnowledgeDocument, KnowledgeIngestJob
from tests.conftest import make_token
from tests.runtime_helpers import FakeJavaClient

STORE_A = "aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa"
STORE_B = "bbbbbbbb-bbbb-7bbb-8bbb-bbbbbbbbbbbb"
PLATFORM_ID = "00000000-0000-7000-8000-0000000000aa"
ADMIN_A = "11111111-1111-7111-8111-111111111111"
OPS_A = "22222222-2222-7222-8222-222222222222"
CS_A = "33333333-3333-7333-8333-333333333333"
APPROVER_A = "44444444-4444-7444-8444-444444444444"
ADMIN_B = "55555555-5555-7555-8555-555555555555"
OUTSIDER = "66666666-6666-7666-8666-666666666666"


def _idem() -> str:
    return f"idem-{uuid.uuid4()}"


def _client(runtime_settings, rsa_keypair):
    settings = runtime_settings.model_copy(
        update={
            "embedding_backend": "fake",
            "reranker_backend": "fake",
            "rag_chunk_tokens": 30,
            "rag_chunk_overlap": 5,
            "rag_top_k": 8,
            "rag_rerank_top_n": 5,
        }
    )
    fake_java = FakeJavaClient(
        strict_roles=True,
        roles_by_user_store={
            (ADMIN_A, STORE_A): ["STORE_ADMIN"],
            (OPS_A, STORE_A): ["OPS"],
            (CS_A, STORE_A): ["CS"],
            (APPROVER_A, STORE_A): ["APPROVER"],
            (ADMIN_B, STORE_B): ["STORE_ADMIN"],
        },
    )
    app = create_app(settings, configure_logging=False, start_background_tasks=False)
    app.state.java_client = fake_java
    return app, TestClient(app), fake_java


def _auth(rsa_keypair, user_id: str, platform_role: str | None = "NONE") -> dict[str, str]:
    token = make_token(rsa_keypair, sub=user_id, platform_role=platform_role)
    return {"Authorization": f"Bearer {token}"}


def _create_doc(
    client: TestClient,
    headers: dict[str, str],
    *,
    store_id: str | None,
    title: str,
    content: str,
    doc_type: str = "POLICY",
    version: str = "v1",
    key: str | None = None,
):
    body = {
        "store_id": store_id,
        "doc_type": doc_type,
        "title": title,
        "version": version,
        "content": content,
        "source": "docs/test.md",
    }
    return client.post(
        "/api/agent/knowledge/documents",
        json=body,
        headers={**headers, "Idempotency-Key": key or _idem()},
    )


def test_knowledge_api_authentication_authorization_and_cross_store(
    runtime_settings, rsa_keypair, db_engine, db_session_factory
) -> None:
    app, client, fake_java = _client(runtime_settings, rsa_keypair)
    platform_headers = _auth(rsa_keypair, PLATFORM_ID, "PLATFORM_ADMIN")
    admin_a = _auth(rsa_keypair, ADMIN_A)
    ops_a = _auth(rsa_keypair, OPS_A)
    cs_a = _auth(rsa_keypair, CS_A)
    approver_a = _auth(rsa_keypair, APPROVER_A)
    admin_b = _auth(rsa_keypair, ADMIN_B)
    outsider = _auth(rsa_keypair, OUTSIDER)
    try:
        with client:
            assert client.get("/api/agent/knowledge/documents").status_code == 401
            assert client.post("/api/agent/knowledge/search", json={"query": "x"}).status_code == 401

            # Only platform admin manages GLOBAL documents.
            forbidden_global = _create_doc(
                client, admin_a, store_id=None, title="全局政策", content="全局内容"
            )
            assert forbidden_global.status_code == 403
            assert forbidden_global.json()["code"] == "FORBIDDEN"
            missing_idem = client.post(
                "/api/agent/knowledge/documents",
                json={
                    "store_id": None,
                    "doc_type": "POLICY",
                    "title": "全局政策",
                    "version": "v1",
                    "content": "全局内容",
                },
                headers=platform_headers,
            )
            assert missing_idem.status_code == 400
            global_created = _create_doc(
                client, platform_headers, store_id=None, title="全局政策", content="全局内容"
            )
            assert global_created.status_code == 201
            global_id = global_created.json()["data"]["document_id"]
            assert global_created.json()["data"]["scope_key"] == "GLOBAL"
            assert global_created.json()["data"]["store_id"] is None
            assert global_created.json()["data"]["status"] == "DRAFT"

            # Global list requires PLATFORM_ADMIN.
            assert client.get(
                "/api/agent/knowledge/documents", headers=platform_headers
            ).json()["data"]["total"] == 1
            assert client.get("/api/agent/knowledge/documents", headers=admin_a).status_code == 403
            # Platform admin cannot manage store documents without membership.
            assert client.get(f"/api/agent/knowledge/documents/{global_id}", headers=admin_a).status_code == 403

            # Store roles: STORE_ADMIN/OPS manage; CS/APPROVER read-only.
            store_doc = _create_doc(
                client, admin_a, store_id=STORE_A, title="A店政策", content="A 店退款内容"
            )
            assert store_doc.status_code == 201
            store_doc_id = store_doc.json()["data"]["document_id"]
            assert store_doc.json()["data"]["scope_key"] == STORE_A
            assert store_doc.json()["data"]["created_by"] == ADMIN_A

            ops_doc = _create_doc(
                client, ops_a, store_id=STORE_A, title="A店运营政策", content="A 店运营内容"
            )
            assert ops_doc.status_code == 201
            assert _create_doc(
                client, cs_a, store_id=STORE_A, title="CS草稿", content="CS 不能写"
            ).status_code == 403
            assert _create_doc(
                client, approver_a, store_id=STORE_A, title="审批人草稿", content="审批人不能写"
            ).status_code == 403
            assert _create_doc(
                client, admin_a, store_id=STORE_B, title="越店创建", content="越店"
            ).status_code == 403

            # Extra fields / invalid body -> 400.
            extra = client.post(
                "/api/agent/knowledge/documents",
                json={
                    "store_id": STORE_A,
                    "doc_type": "POLICY",
                    "title": "非法字段",
                    "version": "v1",
                    "content": "x",
                    "status": "PUBLISHED",
                },
                headers={**admin_a, "Idempotency-Key": _idem()},
            )
            assert extra.status_code == 400

            # CS/APPROVER can read list/detail/chunks/search.
            listed_cs = client.get(
                f"/api/agent/knowledge/documents?store_id={STORE_A}", headers=cs_a
            )
            assert listed_cs.status_code == 200
            assert listed_cs.json()["data"]["total"] == 2
            assert client.get(
                f"/api/agent/knowledge/documents/{store_doc_id}", headers=cs_a
            ).status_code == 200
            assert client.get(
                f"/api/agent/knowledge/documents/{store_doc_id}/chunks", headers=approver_a
            ).status_code == 200
            assert client.post(
                "/api/agent/knowledge/search",
                json={"query": "退款", "store_id": STORE_A},
                headers=cs_a,
            ).status_code == 200

            # Read-only roles cannot mutate.
            for headers in (cs_a, approver_a):
                assert client.put(
                    f"/api/agent/knowledge/documents/{store_doc_id}",
                    json={"content": "修改"},
                    headers={**headers, "Idempotency-Key": _idem()},
                ).status_code == 403
                assert client.post(
                    f"/api/agent/knowledge/documents/{store_doc_id}/publish",
                    headers={**headers, "Idempotency-Key": _idem()},
                ).status_code == 403
                assert client.post(
                    f"/api/agent/knowledge/documents/{store_doc_id}/archive",
                    headers={**headers, "Idempotency-Key": _idem()},
                ).status_code == 403
                assert client.post(
                    f"/api/agent/knowledge/documents/{store_doc_id}/reindex",
                    headers={**headers, "Idempotency-Key": _idem()},
                ).status_code == 403

            # Cross-store isolation for store B and unaffiliated user.
            store_b_doc = _create_doc(
                client, admin_b, store_id=STORE_B, title="B店政策", content="B 店内容"
            )
            assert store_b_doc.status_code == 201
            store_b_id = store_b_doc.json()["data"]["document_id"]
            assert store_b_doc.json()["data"]["scope_key"] == STORE_B
            for path in (
                f"/api/agent/knowledge/documents/{store_b_id}",
                f"/api/agent/knowledge/documents/{store_b_id}/chunks",
            ):
                response = client.get(path, headers=admin_a)
                assert response.status_code == 403
                assert response.json()["code"] == "CROSS_STORE_ACCESS"
            cross_list = client.get(
                f"/api/agent/knowledge/documents?store_id={STORE_B}", headers=admin_a
            )
            assert cross_list.status_code == 403
            assert cross_list.json()["code"] == "CROSS_STORE_ACCESS"
            assert client.post(
                "/api/agent/knowledge/search",
                json={"query": "内容", "store_id": STORE_B},
                headers=admin_a,
            ).status_code == 403

            outsider_list = client.get(
                f"/api/agent/knowledge/documents?store_id={STORE_A}", headers=outsider
            )
            assert outsider_list.status_code == 403
            assert outsider_list.json()["code"] == "CROSS_STORE_ACCESS"
            assert client.get(
                f"/api/agent/knowledge/documents/{store_doc_id}", headers=outsider
            ).status_code == 403
            assert client.get(
                f"/api/agent/knowledge/documents/{store_doc_id}", headers=platform_headers
            ).status_code == 403

            # Unauthorized JWT rejected.
            assert client.get(
                "/api/agent/knowledge/documents", headers={"Authorization": "Bearer bad.jwt.token"}
            ).status_code == 401
    finally:
        client.close()


def test_knowledge_api_crud_publish_reindex_archive_search_idempotency(
    runtime_settings, rsa_keypair, db_engine, db_session_factory
) -> None:
    app, client, _ = _client(runtime_settings, rsa_keypair)
    admin_a = _auth(rsa_keypair, ADMIN_A)
    cs_a = _auth(rsa_keypair, CS_A)
    try:
        with client:
            content = (
                "# 退款政策\n\n订单支付后七天内可以申请退款，退款需要校验订单状态。"
                "\n\n超过七天不支持无理由退款。"
            )
            create_key = _idem()
            body = {
                "store_id": STORE_A,
                "doc_type": "POLICY",
                "title": "退款政策",
                "version": "v1",
                "content": content,
                "source": "docs/refund.md",
            }
            created = client.post(
                "/api/agent/knowledge/documents",
                json=body,
                headers={**admin_a, "Idempotency-Key": create_key},
            )
            assert created.status_code == 201
            doc = created.json()["data"]
            doc_id = doc["document_id"]
            assert doc["status"] == "DRAFT"
            assert doc["checksum"] == hashlib.sha256(content.encode()).hexdigest()
            assert doc["created_by"] == ADMIN_A
            assert doc["created_at"].endswith("Z")
            assert doc["effective_from"] is None and doc["effective_to"] is None

            # Same idempotency key replays same document; different body conflicts.
            replay = client.post(
                "/api/agent/knowledge/documents",
                json=body,
                headers={**admin_a, "Idempotency-Key": create_key},
            )
            assert replay.status_code == 201
            assert replay.json()["data"]["document_id"] == doc_id
            conflict = client.post(
                "/api/agent/knowledge/documents",
                json={**body, "content": "different content"},
                headers={**admin_a, "Idempotency-Key": create_key},
            )
            assert conflict.status_code == 409
            assert conflict.json()["code"] == "IDEMPOTENCY_CONFLICT"
            with db_session_factory() as session:
                assert len(session.execute(select(KnowledgeDocument)).scalars().all()) == 1

            # Update DRAFT in place with idempotency.
            update_key = _idem()
            new_content = (
                "# 退款政策\n\n订单支付后七天内可以申请退款，退款需要校验订单状态与支付流水。"
                "\n\n超过七天不支持无理由退款，质量问题除外。"
            )
            updated = client.put(
                f"/api/agent/knowledge/documents/{doc_id}",
                json={"content": new_content, "source": "docs/refund-v1.md"},
                headers={**admin_a, "Idempotency-Key": update_key},
            )
            assert updated.status_code == 200
            assert updated.json()["data"]["document_id"] == doc_id
            assert updated.json()["data"]["checksum"] == hashlib.sha256(new_content.encode()).hexdigest()
            assert updated.json()["data"]["source"] == "docs/refund-v1.md"
            update_replay = client.put(
                f"/api/agent/knowledge/documents/{doc_id}",
                json={"content": new_content, "source": "docs/refund-v1.md"},
                headers={**admin_a, "Idempotency-Key": update_key},
            )
            assert update_replay.status_code == 200
            assert update_replay.json()["data"]["content"] == new_content

            # Publish creates INGEST job and indexed chunks.
            publish_key = _idem()
            published = client.post(
                f"/api/agent/knowledge/documents/{doc_id}/publish",
                headers={**admin_a, "Idempotency-Key": publish_key},
            )
            assert published.status_code == 200
            op = published.json()["data"]
            assert op["status"] == "PUBLISHED"
            assert op["ingest_job_id"]
            assert op["job"]["action"] == "INGEST"
            assert op["job"]["status"] == "SUCCEEDED"
            assert op["job"]["finished_at"]
            publish_replay = client.post(
                f"/api/agent/knowledge/documents/{doc_id}/publish",
                headers={**admin_a, "Idempotency-Key": publish_key},
            )
            assert publish_replay.json()["data"]["ingest_job_id"] == op["ingest_job_id"]
            publish_again = client.post(
                f"/api/agent/knowledge/documents/{doc_id}/publish",
                headers={**admin_a, "Idempotency-Key": _idem()},
            )
            assert publish_again.status_code == 409
            assert publish_again.json()["code"] == "STATE_CONFLICT"

            chunks_resp = client.get(
                f"/api/agent/knowledge/documents/{doc_id}/chunks", headers=cs_a
            )
            assert chunks_resp.status_code == 200
            chunks_data = chunks_resp.json()["data"]
            assert chunks_data["total"] == len(chunks_data["items"]) >= 2
            assert [item["chunk_no"] for item in chunks_data["items"]] == list(
                range(1, chunks_data["total"] + 1)
            )
            assert all(item["vector_status"] == "INDEXED" for item in chunks_data["items"])
            assert all(item["token_count"] <= 30 for item in chunks_data["items"])
            original_chunk_ids = [item["chunk_id"] for item in chunks_data["items"]]

            # Search returns contract fields and respects top_k / store scope.
            search = client.post(
                "/api/agent/knowledge/search",
                json={"query": "退款申请 订单状态", "store_id": STORE_A, "top_k": 2},
                headers=cs_a,
            )
            assert search.status_code == 200
            search_data = search.json()["data"]
            assert search_data["query"] == "退款申请 订单状态"
            assert 1 <= len(search_data["items"]) <= 2
            hit = search_data["items"][0]
            assert set(hit) == {
                "chunk_id",
                "document_id",
                "document_version",
                "chunk_no",
                "title",
                "doc_type",
                "content",
                "score",
                "rerank_score",
                "source",
            }
            assert hit["document_id"] == doc_id
            assert hit["document_version"] == "v1"
            assert hit["source"] == "docs/refund-v1.md"
            assert hit["score"] > 0
            assert "退款" in hit["content"]

            empty = client.post(
                "/api/agent/knowledge/search",
                json={"query": "zzzz不存在关键词qqqq", "store_id": STORE_A},
                headers=cs_a,
            )
            assert empty.status_code == 200
            assert empty.json()["data"]["items"] == []
            # Store-scoped document is not returned when only GLOBAL scope is searched.
            global_scope_search = client.post(
                "/api/agent/knowledge/search",
                json={"query": "退款申请 订单状态"},
                headers=cs_a,
            )
            assert global_scope_search.status_code == 200
            assert global_scope_search.json()["data"]["items"] == []

            # Reindex idempotent: same key returns same job; new key new job; chunk IDs stable.
            reindex_key = _idem()
            reindexed = client.post(
                f"/api/agent/knowledge/documents/{doc_id}/reindex",
                headers={**admin_a, "Idempotency-Key": reindex_key},
            )
            assert reindexed.status_code == 200
            reindex_data = reindexed.json()["data"]
            assert reindex_data["job"]["action"] == "REINDEX"
            assert reindex_data["job"]["status"] == "SUCCEEDED"
            reindex_replay = client.post(
                f"/api/agent/knowledge/documents/{doc_id}/reindex",
                headers={**admin_a, "Idempotency-Key": reindex_key},
            )
            assert reindex_replay.json()["data"]["ingest_job_id"] == reindex_data["ingest_job_id"]
            reindex_again = client.post(
                f"/api/agent/knowledge/documents/{doc_id}/reindex",
                headers={**admin_a, "Idempotency-Key": _idem()},
            )
            assert reindex_again.status_code == 200
            assert reindex_again.json()["data"]["ingest_job_id"] != reindex_data["ingest_job_id"]
            chunks_after = client.get(
                f"/api/agent/knowledge/documents/{doc_id}/chunks", headers=cs_a
            ).json()["data"]
            assert [item["chunk_id"] for item in chunks_after["items"]] == original_chunk_ids
            with db_session_factory() as session:
                actions = [
                    job.action
                    for job in session.execute(
                        select(KnowledgeIngestJob)
                        .where(KnowledgeIngestJob.document_id == doc_id)
                        .order_by(KnowledgeIngestJob.created_at)
                    ).scalars().all()
                ]
                assert actions == ["INGEST", "REINDEX", "REINDEX"]

            # Editing PUBLISHED document creates new DRAFT version; old stays searchable until publish.
            v2 = client.put(
                f"/api/agent/knowledge/documents/{doc_id}",
                json={"content": "电子发票在订单完成后三天内开具，支持下载。"},
                headers={**admin_a, "Idempotency-Key": _idem()},
            )
            assert v2.status_code == 200
            v2_data = v2.json()["data"]
            assert v2_data["document_id"] != doc_id
            assert v2_data["status"] == "DRAFT"
            assert v2_data["version"] == "v2"
            old_detail = client.get(
                f"/api/agent/knowledge/documents/{doc_id}", headers=cs_a
            ).json()["data"]
            assert old_detail["status"] == "PUBLISHED"
            assert old_detail["document_id"] == doc_id

            # Publishing v2 archives v1; search returns only v2.
            v2_id = v2_data["document_id"]
            publish_v2 = client.post(
                f"/api/agent/knowledge/documents/{v2_id}/publish",
                headers={**admin_a, "Idempotency-Key": _idem()},
            )
            assert publish_v2.status_code == 200
            assert client.get(
                f"/api/agent/knowledge/documents/{doc_id}", headers=cs_a
            ).json()["data"]["status"] == "ARCHIVED"
            hits_v2 = client.post(
                "/api/agent/knowledge/search",
                json={"query": "电子发票 三天内开具", "store_id": STORE_A, "top_k": 10},
                headers=cs_a,
            ).json()["data"]["items"]
            assert hits_v2 and all(item["document_id"] == v2_id for item in hits_v2)
            assert hits_v2[0]["document_version"] == "v2"

            # Archive v2 removes it from search; repeated transitions conflict.
            archive_key = _idem()
            archived = client.post(
                f"/api/agent/knowledge/documents/{v2_id}/archive",
                headers={**admin_a, "Idempotency-Key": archive_key},
            )
            assert archived.status_code == 200
            archive_data = archived.json()["data"]
            assert archive_data["status"] == "ARCHIVED"
            assert archive_data["job"]["action"] == "ARCHIVE"
            assert archive_data["job"]["status"] == "SUCCEEDED"
            archive_replay = client.post(
                f"/api/agent/knowledge/documents/{v2_id}/archive",
                headers={**admin_a, "Idempotency-Key": archive_key},
            )
            assert archive_replay.status_code == 200
            assert archive_replay.json()["data"]["ingest_job_id"] == archive_data["ingest_job_id"]
            assert client.post(
                f"/api/agent/knowledge/documents/{v2_id}/archive",
                headers={**admin_a, "Idempotency-Key": _idem()},
            ).status_code == 409
            assert client.post(
                f"/api/agent/knowledge/documents/{v2_id}/publish",
                headers={**admin_a, "Idempotency-Key": _idem()},
            ).status_code == 409
            assert client.post(
                f"/api/agent/knowledge/documents/{v2_id}/reindex",
                headers={**admin_a, "Idempotency-Key": _idem()},
            ).status_code == 409
            assert client.put(
                f"/api/agent/knowledge/documents/{v2_id}",
                json={"content": "不能修改归档"},
                headers={**admin_a, "Idempotency-Key": _idem()},
            ).status_code == 409
            after_archive = client.post(
                "/api/agent/knowledge/search",
                json={"query": "电子发票 三天内开具", "store_id": STORE_A},
                headers=cs_a,
            )
            assert after_archive.json()["data"]["items"] == []

            draft2 = _create_doc(
                client, admin_a, store_id=STORE_A, title="未发布草稿", content="草稿内容"
            )
            draft2_id = draft2.json()["data"]["document_id"]
            assert client.post(
                f"/api/agent/knowledge/documents/{draft2_id}/reindex",
                headers={**admin_a, "Idempotency-Key": _idem()},
            ).status_code == 409
    finally:
        client.close()


def test_knowledge_api_global_scope_pagination_and_audit_log(
    runtime_settings, rsa_keypair, db_engine, db_session_factory, caplog
) -> None:
    app, client, _ = _client(runtime_settings, rsa_keypair)
    platform_headers = _auth(rsa_keypair, PLATFORM_ID, "PLATFORM_ADMIN")
    admin_a = _auth(rsa_keypair, ADMIN_A)
    admin_b = _auth(rsa_keypair, ADMIN_B)
    cs_a = _auth(rsa_keypair, CS_A)
    try:
        with caplog.at_level(logging.INFO, logger="shopops.knowledge"):
            with client:
                global_doc = _create_doc(
                    client,
                    platform_headers,
                    store_id=None,
                    title="全局支付政策",
                    content="支付超时后订单自动取消并释放库存。",
                ).json()["data"]
                assert client.post(
                    f"/api/agent/knowledge/documents/{global_doc['document_id']}/publish",
                    headers={**platform_headers, "Idempotency-Key": _idem()},
                ).status_code == 200
                global_sop = _create_doc(
                    client,
                    platform_headers,
                    store_id=None,
                    title="全局支付 SOP",
                    content="支付超时处理 SOP：检查回调并记录异常。",
                    doc_type="SOP",
                ).json()["data"]
                assert client.post(
                    f"/api/agent/knowledge/documents/{global_sop['document_id']}/publish",
                    headers={**platform_headers, "Idempotency-Key": _idem()},
                ).status_code == 200
                a_doc = _create_doc(
                    client,
                    admin_a,
                    store_id=STORE_A,
                    title="A店支付政策",
                    content="支付超时后 A 店订单自动取消。",
                ).json()["data"]
                assert client.post(
                    f"/api/agent/knowledge/documents/{a_doc['document_id']}/publish",
                    headers={**admin_a, "Idempotency-Key": _idem()},
                ).status_code == 200
                b_doc = _create_doc(
                    client,
                    admin_b,
                    store_id=STORE_B,
                    title="B店支付政策",
                    content="支付超时后 B 店订单自动取消。",
                ).json()["data"]
                assert client.post(
                    f"/api/agent/knowledge/documents/{b_doc['document_id']}/publish",
                    headers={**admin_b, "Idempotency-Key": _idem()},
                ).status_code == 200

                global_list = client.get(
                    "/api/agent/knowledge/documents", headers=platform_headers
                ).json()["data"]
                assert {item["document_id"] for item in global_list["items"]} == {
                    global_doc["document_id"],
                    global_sop["document_id"],
                }
                assert all(item["scope_key"] == "GLOBAL" for item in global_list["items"])

                store_list = client.get(
                    f"/api/agent/knowledge/documents?store_id={STORE_A}",
                    headers=admin_a,
                ).json()["data"]
                assert [item["document_id"] for item in store_list["items"]] == [
                    a_doc["document_id"]
                ]

                # Pagination on store list.
                second = _create_doc(
                    client, admin_a, store_id=STORE_A, title="A店第二个文档", content="库存预警规则。"
                ).json()["data"]
                page1 = client.get(
                    f"/api/agent/knowledge/documents?store_id={STORE_A}&page=1&page_size=1",
                    headers=cs_a,
                ).json()["data"]
                page2 = client.get(
                    f"/api/agent/knowledge/documents?store_id={STORE_A}&page=2&page_size=1",
                    headers=cs_a,
                ).json()["data"]
                assert page1["total"] == 2 and page2["total"] == 2
                assert page1["items"][0]["document_id"] != page2["items"][0]["document_id"]
                assert {page1["items"][0]["document_id"], page2["items"][0]["document_id"]} == {
                    a_doc["document_id"],
                    second["document_id"],
                }

                # Search scope: store A sees GLOBAL + A, never B; no store sees GLOBAL only.
                search_a = client.post(
                    "/api/agent/knowledge/search",
                    json={"query": "支付超时 自动取消", "store_id": STORE_A, "top_k": 10},
                    headers=cs_a,
                ).json()["data"]["items"]
                ids_a = {item["document_id"] for item in search_a}
                assert global_doc["document_id"] in ids_a
                assert a_doc["document_id"] in ids_a
                assert b_doc["document_id"] not in ids_a
                search_global = client.post(
                    "/api/agent/knowledge/search",
                    json={"query": "支付超时 自动取消", "top_k": 10},
                    headers=cs_a,
                ).json()["data"]["items"]
                global_ids = {item["document_id"] for item in search_global}
                assert global_doc["document_id"] in global_ids
                assert global_ids <= {global_doc["document_id"], global_sop["document_id"]}
                assert a_doc["document_id"] not in global_ids
                assert b_doc["document_id"] not in global_ids
                search_sop = client.post(
                    "/api/agent/knowledge/search",
                    json={
                        "query": "支付超时 处理 SOP",
                        "store_id": STORE_A,
                        "doc_type": "SOP",
                        "top_k": 10,
                    },
                    headers=cs_a,
                ).json()["data"]["items"]
                assert search_sop and all(item["doc_type"] == "SOP" for item in search_sop)
                assert {item["document_id"] for item in search_sop} == {global_sop["document_id"]}
                assert client.post(
                    "/api/agent/knowledge/search",
                    json={"query": "支付超时", "store_id": STORE_A},
                    headers=platform_headers,
                ).status_code == 403
    finally:
        client.close()
    audit_records = [record for record in caplog.records if getattr(record, "event", None) == "knowledge.audit"]
    assert audit_records
    assert any(getattr(record, "action", None) == "PUBLISH" for record in audit_records)
    assert all("订单支付超时" not in record.getMessage() for record in audit_records)
