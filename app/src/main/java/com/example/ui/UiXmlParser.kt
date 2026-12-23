package com.example.ui

import com.example.model.UiNode
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader

object UiXmlParser {
    private val BOUNDS_REGEX = Regex("\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]")

    fun parseHierarchyXml(xml: String): Pair<String, List<UiNode>> {
        val nodes = mutableListOf<UiNode>()
        var detectedPackage = ""
        var nextId = 1

        try {
            val factory = XmlPullParserFactory.newInstance()
            val parser = factory.newPullParser()
            parser.setInput(StringReader(xml))

            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG && parser.name == "node") {
                    val pkg = parser.getAttributeValue(null, "package").orEmpty()
                    if (detectedPackage.isEmpty() && pkg.isNotEmpty() && pkg != "com.android.systemui") {
                        detectedPackage = pkg
                    }
                    val text = parser.getAttributeValue(null, "text").orEmpty()
                    val desc = parser.getAttributeValue(null, "content-desc").orEmpty()
                    val resId = parser.getAttributeValue(null, "resource-id").orEmpty()
                    val cls = parser.getAttributeValue(null, "class").orEmpty()
                    val clickable = parser.getAttributeValue(null, "clickable") == "true"
                    val scrollable = parser.getAttributeValue(null, "scrollable") == "true"
                    val editable = cls.contains("EditText", ignoreCase = true)
                    val boundsStr = parser.getAttributeValue(null, "bounds").orEmpty()

                    val match = BOUNDS_REGEX.find(boundsStr)
                    if (match != null) {
                        val left = match.groupValues[1].toIntOrNull() ?: 0
                        val top = match.groupValues[2].toIntOrNull() ?: 0
                        val right = match.groupValues[3].toIntOrNull() ?: 0
                        val bottom = match.groupValues[4].toIntOrNull() ?: 0
                        val cx = (left + right) / 2
                        val cy = (top + bottom) / 2
                        val width = right - left
                        val height = bottom - top

                        val meaningful = (clickable || editable || scrollable || text.isNotBlank() || desc.isNotBlank()) &&
                            width > 4 && height > 4

                        if (meaningful) {
                            nodes.add(
                                UiNode(
                                    id = nextId++,
                                    text = text,
                                    contentDesc = desc,
                                    resourceId = resId,
                                    className = cls,
                                    left = left,
                                    top = top,
                                    right = right,
                                    bottom = bottom,
                                    centerX = cx,
                                    centerY = cy,
                                    clickable = clickable,
                                    editable = editable,
                                    scrollable = scrollable,
                                    bounds = boundsStr
                                )
                            )
                        }
                    }
                }
                eventType = parser.next()
            }
        } catch (_: Exception) {
        }

        return detectedPackage to nodes
    }
}
