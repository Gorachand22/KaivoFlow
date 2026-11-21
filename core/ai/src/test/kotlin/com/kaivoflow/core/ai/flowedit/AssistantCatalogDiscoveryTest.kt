package com.kaivoflow.core.ai.flowedit

import com.kaivoflow.core.engine.NodeRegistry
import com.kaivoflow.core.engine.StepContext
import com.kaivoflow.core.engine.StepExecutor
import com.kaivoflow.core.engine.StepResult
import com.kaivoflow.core.model.Lifecycle
import com.kaivoflow.core.model.NodeKind
import com.kaivoflow.core.model.NodeRole
import com.kaivoflow.core.model.NodeSpec
import com.kaivoflow.core.model.ParamOption
import com.kaivoflow.core.model.ParamSpec
import com.kaivoflow.core.model.ParamType
import com.kaivoflow.core.model.StepCategory
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantCatalogDiscoveryTest {

    private fun testSpec(
        id: String,
        title: String,
        subtitle: String,
        category: StepCategory,
        categoryPath: String = "",
        keywords: List<String> = emptyList(),
        kind: NodeKind = NodeKind.Action,
        params: List<ParamSpec> = emptyList(),
        outputs: Int = 1,
        outputLabels: List<String> = emptyList(),
    ) = NodeSpec(
        id = id,
        title = title,
        category = category,
        categoryPath = categoryPath,
        subtitle = subtitle,
        iconKey = "icon",
        kind = kind,
        role = NodeRole.Main,
        lifecycle = Lifecycle.Stable,
        keywords = keywords.toImmutableList(),
        params = params.toImmutableList(),
        outputs = outputs,
        outputLabels = outputLabels.toImmutableList(),
    )

    private val specs = listOf(
        testSpec(
            id = "spark.manual",
            title = "Manual Start",
            subtitle = "Trigger flow with a manual tap",
            category = StepCategory.Trigger,
            kind = NodeKind.Trigger,
            keywords = listOf("button", "tap", "start"),
        ),
        testSpec(
            id = "spark.battery",
            title = "Battery Level Trigger",
            subtitle = "Runs when battery level crosses threshold",
            category = StepCategory.Trigger,
            kind = NodeKind.Trigger,
            keywords = listOf("power", "charge", "battery"),
            params = listOf(
                ParamSpec("threshold", "Threshold Percentage", ParamType.Number, required = true, default = 20),
            ),
        ),
        testSpec(
            id = "device.notify",
            title = "Send Notification",
            subtitle = "Display a system notification or alert",
            category = StepCategory.Device,
            keywords = listOf("alert", "push", "notification"),
            params = listOf(
                ParamSpec("title", "Title", ParamType.Text, required = true),
                ParamSpec("body", "Message Body", ParamType.Multiline, required = true),
            ),
        ),
        testSpec(
            id = "app.google_sheets",
            title = "Google Sheets",
            subtitle = "Read, append or update rows in Google Sheets spreadsheet",
            category = StepCategory.Saas,
            categoryPath = "app/productivity",
            keywords = listOf("spreadsheet", "excel", "sheets", "rows"),
            params = listOf(
                ParamSpec("operation", "Operation", ParamType.Select, required = true, default = "appendRow", options = persistentListOf(
                    ParamOption("appendRow", "Append Row"),
                    ParamOption("readRows", "Read Rows"),
                    ParamOption("updateRow", "Update Row"),
                )),
                ParamSpec("spreadsheetId", "Spreadsheet ID", ParamType.Text, required = true, hint = "Google Sheet file ID"),
                ParamSpec("range", "Sheet Range", ParamType.Text, default = "Sheet1!A:Z"),
            ),
        ),
        testSpec(
            id = "flow.if",
            title = "If Condition",
            subtitle = "Branch based on boolean expression",
            category = StepCategory.Logic,
            outputs = 2,
            outputLabels = listOf("true", "false"),
            params = listOf(
                ParamSpec("condition", "Condition Expression", ParamType.Expression, required = true),
            ),
        ),
    )

    private class FakeExecutor(override val spec: NodeSpec) : StepExecutor {
        override suspend fun execute(context: StepContext): StepResult = StepResult(mapOf(0 to context.input))
    }

    private val fakeRegistry = NodeRegistry(specs.map { FakeExecutor(it) })
    private val catalog = AssistantCatalog(fakeRegistry)

    @Test
    fun `search finds nodes by exact id and keyword`() {
        val sheetResults = catalog.search(query = "sheet")
        assertFalse(sheetResults.isEmpty())
        assertEquals("app.google_sheets", sheetResults.first().spec.id)
        assertTrue(sheetResults.first().score >= 70)

        val batteryResults = catalog.search(query = "battery")
        assertEquals("spark.battery", batteryResults.first().spec.id)
    }

    @Test
    fun `search filters by category`() {
        val saasOnly = catalog.search(query = "", categoryFilter = "saas")
        assertEquals(1, saasOnly.size)
        assertEquals("app.google_sheets", saasOnly.first().spec.id)

        val triggerOnly = catalog.search(query = "", categoryFilter = "trigger")
        assertEquals(2, triggerOnly.size)
    }

    @Test
    fun `search ranks exact ID matches highest`() {
        val results = catalog.search(query = "device.notify")
        assertEquals("device.notify", results.first().spec.id)
        assertEquals(100, results.first().score)
    }

    @Test
    fun `formatSearchResults produces clean output with category and kind`() {
        val results = catalog.search(query = "notify")
        val formatted = catalog.formatSearchResults(results, "notify")
        assertTrue(formatted.contains("device.notify"))
        assertTrue(formatted.contains("category: Device"))
        assertTrue(formatted.contains("kind: Action"))
        assertTrue(formatted.contains("get_node_schema"))
    }

    @Test
    fun `formatSchema returns complete node parameter schema`() {
        val schema = catalog.formatSchema("app.google_sheets")
        assertTrue(schema.contains("Node Schema for 'app.google_sheets'"))
        assertTrue(schema.contains("Title: Google Sheets"))
        assertTrue(schema.contains("operation: Select (required)"))
        assertTrue(schema.contains("spreadsheetId: Text (required)"))
        assertTrue(schema.contains("range: Text"))
    }

    @Test
    fun `formatSchema performs deep inspection on a specific parameter`() {
        val paramDetail = catalog.formatSchema("app.google_sheets", parameterKey = "operation")
        assertTrue(paramDetail.contains("Parameter Detail for 'app.google_sheets.operation'"))
        assertTrue(paramDetail.contains("Type: Select"))
        assertTrue(paramDetail.contains("Required: true"))
        assertTrue(paramDetail.contains("Default: appendRow"))
        assertTrue(paramDetail.contains("appendRow (Append Row)"))
        assertTrue(paramDetail.contains("readRows (Read Rows)"))
    }

    @Test
    fun `categoriesSummary reports all categories and node counts`() {
        val summary = catalog.categoriesSummary()
        assertTrue(summary.contains("Available Node Categories:"))
        assertTrue(summary.contains("Category 'Trigger'"))
        assertTrue(summary.contains("Category 'Saas'"))
        assertTrue(summary.contains("search_nodes"))
    }

    @Test
    fun `stepIndexCompact lists all steps without parameter bloat`() {
        val compact = catalog.stepIndexCompact()
        assertTrue(compact.contains("Triggers (a Flow starts at one of these):"))
        assertTrue(compact.contains("- `spark.manual`: Manual Start"))
        assertTrue(compact.contains("- `spark.battery`: Battery Level Trigger"))
        assertTrue(compact.contains("- `device.notify`: Send Notification"))
        assertTrue(compact.contains("- `app.google_sheets`: Google Sheets"))
        // Confirms parameters are NOT dumped in the compact index
        assertFalse(compact.contains("spreadsheetId*"))
        assertFalse(compact.contains("Settings:"))
    }
}
