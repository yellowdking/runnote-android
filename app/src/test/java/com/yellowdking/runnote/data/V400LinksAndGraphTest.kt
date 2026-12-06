package com.yellowdking.runnote.data

import com.yellowdking.runnote.core.links.NoteLinkGraphEngine
import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class V400LinksAndGraphTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private fun newVault(dir: File): VaultManager =
        VaultManager(dataDir = dir, kdfIterations = 1_000, historyMinIntervalMs = 0L)

    @Test
    fun parseWikiLinksHtmlRoundTripAndResolveBidirectionalRelations() {
        val vaultDir = File(tmpDir.root, "vault_v400_wikilinks")
        val vm = newVault(vaultDir)
        vm.initVault("local", "")
        vm.listNotes(trashed = false).forEach { vm.deleteNote(it.id, permanent = true) }

        val specNote = vm.createNote(
            type = "text",
            title = "接口规范",
            content = buildJsonObject {
                put("markdown", "# 接口规范\n统一返回结构说明")
                put("html", markdownToHtml("# 接口规范\n统一返回结构说明"))
                put("embeds", buildJsonArray {})
            },
        )

        val syncHtml = """
            <p>桌面记录关联 <a class="rn-wikilink" data-note-id="${specNote.id}" data-note-title="接口规范">[[接口规范]]</a> 与 <a class="rn-wikilink" data-note-id="" data-note-title="架构总览">[[架构总览]]</a></p>
            <pre><code>[[忽略代码块链接]]</code></pre>
        """.trimIndent()
        val syncNote = vm.createNote(
            type = "text",
            title = "桌面同步备忘",
            content = buildJsonObject {
                put("markdown", "")
                put("html", syncHtml)
                put("embeds", buildJsonArray {})
            },
        )

        val archMd = """
            # 架构总览
            基础规范参见 [[接口规范]]，跨端同步参见 [[${syncNote.id}|桌面同步备忘]]，后续规划 [[待建模块]]。
            内联代码 `[[忽略内联代码]]` 不应解析。
            ```markdown
            [[忽略围栏代码块]]
            ```
        """.trimIndent()
        val renderedArchHtml = markdownToHtml(archMd)
        assertTrue(renderedArchHtml.contains("""class="rn-wikilink""""))
        assertTrue(renderedArchHtml.contains("""data-note-id="${syncNote.id}""""))
        assertTrue(renderedArchHtml.contains("""data-note-title="接口规范""""))

        val roundTrippedMd = htmlToMarkdown(renderedArchHtml)
        assertTrue(roundTrippedMd.contains("[[接口规范]]"))
        assertTrue(roundTrippedMd.contains("[[${syncNote.id}|桌面同步备忘]]"))

        val archNote = vm.createNote(
            type = "text",
            title = "架构总览",
            content = buildJsonObject {
                put("markdown", archMd)
                put("html", renderedArchHtml)
                put("embeds", buildJsonArray {})
            },
        )

        val trashedDraft = vm.createNote(
            type = "text",
            title = "废弃草稿",
            content = buildJsonObject {
                put("markdown", "引用 [[接口规范]]")
                put("html", markdownToHtml("引用 [[接口规范]]"))
                put("embeds", buildJsonArray {})
            },
        )
        vm.deleteNote(trashedDraft.id, permanent = false)

        val archRelations = NoteLinkGraphEngine.getRelationsForNote(vm, archNote.id)
        assertEquals(3, archRelations.outgoing.size)
        assertEquals(
            listOf(specNote.id, syncNote.id, ""),
            archRelations.outgoing.map { it.noteId },
        )
        assertEquals(
            listOf("接口规范", "桌面同步备忘", "待建模块"),
            archRelations.outgoing.map { it.noteTitle },
        )
        assertEquals(
            listOf(true, true, false),
            archRelations.outgoing.map { it.exists },
        )
        assertFalse(archRelations.outgoing.any { "忽略" in it.noteTitle })

        assertEquals(1, archRelations.backlinks.size)
        assertEquals(syncNote.id, archRelations.backlinks[0].sourceNoteId)
        assertEquals("桌面同步备忘", archRelations.backlinks[0].sourceNoteTitle)
        assertEquals(NoteLinkGraphEngine.KIND_WIKILINK, archRelations.backlinks[0].kind)

        val specRelations = NoteLinkGraphEngine.getRelationsForNote(vm, specNote.id)
        assertEquals(
            setOf(archNote.id, syncNote.id),
            specRelations.backlinks.map { it.sourceNoteId }.toSet(),
        )
        assertFalse(specRelations.backlinks.any { it.sourceNoteId == trashedDraft.id })

        vm.forceClearMemory()
    }

    @Test
    fun mountAndUnmountNoteOnTopologyAndMindmapNodesResolvesViaNodeLabelAndPersists() {
        val vaultDir = File(tmpDir.root, "vault_v400_nodemounts")
        val vm = newVault(vaultDir)
        vm.initVault("local", "")
        vm.listNotes(trashed = false).forEach { vm.deleteNote(it.id, permanent = true) }

        val runbookNote = vm.createNote(
            type = "text",
            title = "网关巡检手册",
            content = buildJsonObject {
                put("markdown", "每日核查主备链路状态")
                put("html", markdownToHtml("每日核查主备链路状态"))
                put("embeds", buildJsonArray {})
            },
        )

        val topoNote = vm.createNote(
            type = "topology",
            title = "机房核心拓扑",
            content = buildJsonObject {
                put(
                    "nodes",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("id", "router-core-1")
                                put("type", "router")
                                put("name", "核心网关")
                                put("x", 160.0)
                                put("y", 120.0)
                            }
                        )
                        add(
                            buildJsonObject {
                                put("id", "switch-agg-1")
                                put("type", "switch")
                                put("name", "汇聚交换机")
                                put("x", 360.0)
                                put("y", 120.0)
                            }
                        )
                    },
                )
                put("edges", buildJsonArray {})
            },
        )

        val mountedTopo = NoteLinkGraphEngine.mountNoteOnNode(
            vault = vm,
            diagramNoteId = topoNote.id,
            nodeId = "router-core-1",
            targetNoteId = runbookNote.id,
        )
        val nodeLinksJson = mountedTopo.content["nodeLinks"] as? JsonObject
        assertNotNull(nodeLinksJson)
        val routerMountArr = nodeLinksJson!!["router-core-1"] as? JsonArray
        assertNotNull(routerMountArr)
        assertEquals(1, routerMountArr!!.size)
        val firstMountObj = routerMountArr[0] as JsonObject
        assertEquals(runbookNote.id, firstMountObj["noteId"]?.jsonPrimitive?.contentOrNull)
        assertEquals("网关巡检手册", firstMountObj["noteTitle"]?.jsonPrimitive?.contentOrNull)

        // Mount a newly auto-created note onto the same router node
        NoteLinkGraphEngine.mountNoteOnNode(
            vault = vm,
            diagramNoteId = topoNote.id,
            nodeId = "router-core-1",
            createTitle = "故障应急预案",
        )
        val createdPlanSummary = vm.listNotes(trashed = false).first { it.title == "故障应急预案" }

        // Verify cross-platform Mindmap `root` tree node label resolution as well
        val mindmapNote = vm.createNote(
            type = "mindmap",
            title = "安全演练导图",
            content = buildJsonObject {
                put(
                    "root",
                    buildJsonObject {
                        put("id", "mm-root")
                        put("text", "安全体系")
                        put(
                            "children",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("id", "mm-branch-edge")
                                        put("text", "边界防护分支")
                                        put("children", buildJsonArray {})
                                    }
                                )
                            },
                        )
                    },
                )
            },
        )
        NoteLinkGraphEngine.mountNoteOnNode(
            vault = vm,
            diagramNoteId = mindmapNote.id,
            nodeId = "mm-branch-edge",
            targetNoteId = runbookNote.id,
        )

        vm.forceClearMemory()
        val reloadVm = newVault(vaultDir)
        reloadVm.unlock("")

        val runbookRelations = NoteLinkGraphEngine.getRelationsForNote(reloadVm, runbookNote.id)
        val topoBacklink = runbookRelations.backlinks.firstOrNull {
            it.sourceNoteId == topoNote.id && it.kind == NoteLinkGraphEngine.KIND_NODE_MOUNT
        }
        assertNotNull(topoBacklink)
        assertEquals("router-core-1", topoBacklink!!.viaNodeId)
        assertEquals("核心网关", topoBacklink.viaNodeLabel)

        val mindmapBacklink = runbookRelations.backlinks.firstOrNull {
            it.sourceNoteId == mindmapNote.id && it.kind == NoteLinkGraphEngine.KIND_NODE_MOUNT
        }
        assertNotNull(mindmapBacklink)
        assertEquals("mm-branch-edge", mindmapBacklink!!.viaNodeId)
        assertEquals("边界防护分支", mindmapBacklink.viaNodeLabel)

        val topoRelations = NoteLinkGraphEngine.getRelationsForNote(reloadVm, topoNote.id)
        assertEquals(
            setOf(runbookNote.id, createdPlanSummary.id),
            topoRelations.nodeMounts["router-core-1"]?.map { it.noteId }?.toSet(),
        )

        // Unmount runbookNote from topology node and verify backlink removal
        NoteLinkGraphEngine.unmountNoteFromNode(
            vault = reloadVm,
            diagramNoteId = topoNote.id,
            nodeId = "router-core-1",
            targetNoteId = runbookNote.id,
        )
        val afterUnmountRunbookRel = NoteLinkGraphEngine.getRelationsForNote(reloadVm, runbookNote.id)
        assertFalse(afterUnmountRunbookRel.backlinks.any { it.sourceNoteId == topoNote.id })
        assertTrue(afterUnmountRunbookRel.backlinks.any { it.sourceNoteId == mindmapNote.id })

        // Unmount remaining note from router-core-1 and verify nodeLinks cleans up empty key
        val cleanedTopo = NoteLinkGraphEngine.unmountNoteFromNode(
            vault = reloadVm,
            diagramNoteId = topoNote.id,
            nodeId = "router-core-1",
            targetNoteId = createdPlanSummary.id,
        )
        assertFalse("nodeLinks" in cleanedTopo.content)

        reloadVm.forceClearMemory()
    }

    @Test
    fun resolveOrCreateWikiLinkAndBuildKnowledgeGraphCountsAndDegrees() {
        val vaultDir = File(tmpDir.root, "vault_v400_graph")
        val vm = newVault(vaultDir)
        vm.initVault("local", "")
        vm.listNotes(trashed = false).forEach { vm.deleteNote(it.id, permanent = true) }

        val alpha = vm.createNote(
            type = "text",
            title = "Release Plan",
            content = buildJsonObject {
                put("markdown", "关联 [[核心拓扑]] 与 [[部署核对表]]")
                put("html", markdownToHtml("关联 [[核心拓扑]] 与 [[部署核对表]]"))
                put("embeds", buildJsonArray {})
            },
        )

        // Match existing note case-insensitively and by [[id|title]] without creating duplicates
        val matchedByCase = NoteLinkGraphEngine.resolveOrCreateWikiLink(vm, "[[release plan]]")
        assertEquals(alpha.id, matchedByCase.id)
        val matchedById = NoteLinkGraphEngine.resolveOrCreateWikiLink(vm, "[[${alpha.id}|Renamed Alias]]")
        assertEquals(alpha.id, matchedById.id)
        assertEquals(1, vm.listNotes(trashed = false).size)

        // Auto-create missing note when resolving non-existent wiki-link
        val checklist = NoteLinkGraphEngine.resolveOrCreateWikiLink(vm, "[[部署核对表]]")
        assertEquals("text", checklist.type)
        assertEquals("部署核对表", checklist.title)
        assertEquals(2, vm.listNotes(trashed = false).size)

        val topo = vm.createNote(
            type = "topology",
            title = "核心拓扑",
            content = buildJsonObject {
                put(
                    "nodes",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("id", "gw-1")
                                put("type", "router")
                                put("name", "核心网关")
                            }
                        )
                    },
                )
                put("edges", buildJsonArray {})
            },
        )
        NoteLinkGraphEngine.mountNoteOnNode(
            vault = vm,
            diagramNoteId = topo.id,
            nodeId = "gw-1",
            targetNoteId = checklist.id,
        )

        val isolated = vm.createNote(
            type = "sketch",
            title = "独立草图",
        )

        val graph = NoteLinkGraphEngine.buildKnowledgeGraph(vm)
        assertEquals(4, graph.nodes.size)
        // Directed edges: alpha -> topo, alpha -> checklist, topo -> checklist (3 edges)
        assertEquals(3, graph.edges.size)

        val nodeById = graph.nodes.associateBy { it.id }
        assertEquals(2, nodeById.getValue(alpha.id).outDegree)
        assertEquals(0, nodeById.getValue(alpha.id).inDegree)
        assertEquals(2, nodeById.getValue(alpha.id).degree)

        assertEquals(1, nodeById.getValue(topo.id).outDegree)
        assertEquals(1, nodeById.getValue(topo.id).inDegree)
        assertEquals(2, nodeById.getValue(topo.id).degree)

        assertEquals(0, nodeById.getValue(checklist.id).outDegree)
        assertEquals(2, nodeById.getValue(checklist.id).inDegree)
        assertEquals(2, nodeById.getValue(checklist.id).degree)

        assertEquals(0, nodeById.getValue(isolated.id).degree)

        val mountEdge = graph.edges.first { it.sourceId == topo.id && it.targetId == checklist.id }
        assertEquals(NoteLinkGraphEngine.KIND_NODE_MOUNT, mountEdge.kind)
        assertEquals("核心网关", mountEdge.viaNodeLabel)

        vm.forceClearMemory()
    }
}
