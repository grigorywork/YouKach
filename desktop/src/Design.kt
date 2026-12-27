package ru.youkach.app

import javafx.geometry.Insets
import javafx.geometry.Pos
import javafx.scene.Node
import javafx.scene.control.*
import javafx.scene.layout.*
import javafx.scene.paint.Color
import javafx.scene.shape.*
import javafx.scene.canvas.Canvas
import javafx.scene.paint.*

internal enum class Sign(val path: String) {
    DOWN("M12 3V15M6 9L12 15L18 9M3 15V20H21V15"),
    PAUSE("M8 5V19M16 5V19"),
    PLAY("M7 4L20 12L7 20Z"),
    LINK("M9 15L15 9M10 6L12 4A5.6 5.6 0 0 1 20 12L18 14M6 10L4 12A5.6 5.6 0 0 0 12 20L14 18"),
    FOLDER("M2 5H10L12 7H22V20H2ZM2 10H22"),
    PASTE("M8 5H4V22H20V5H16M8 3H16V8H8Z"),
    TUNE("M2 7H6M12 7H22M2 17H12M18 17H22M6 7A3 3 0 1 0 12 7A3 3 0 1 0 6 7M12 17A3 3 0 1 0 18 17A3 3 0 1 0 12 17"),
    SETTINGS("M10 2H14L15 5L18 6L21 5L23 9L20 12L23 15L21 19L18 18L15 19L14 22H10L9 19L6 18L3 19L1 15L4 12L1 9L3 5L6 6L9 5ZM8 12A4 4 0 1 0 16 12A4 4 0 1 0 8 12"),
    STOP("M5 5L19 19M5 19L19 5"),
    NEXT("M9 5L16 12L9 19"),
    BACK("M15 5L8 12L15 19"),
    CLEAR("M3 6H21M9 6V3H15V6M5 6L6 21H18L19 6M10 10V17M14 10V17"),
    SHARE("M3 9H15V21H3ZM9 15L21 3M13 3H21V11"),
    REPEAT("M3 4V10H9M4 10A8.5 8.5 0 1 1 5 17"),
    CLOCK("M12 7V12L16 14M3 12A9 9 0 1 1 21 12A9 9 0 1 1 3 12"),
    CHECK("M4 12L10 18L21 6"),
    QUALITY("M2 5H22V19H2ZM9 9L15 12L9 15Z"),
    GRID("M3 3H10V10H3ZM14 3H21V10H14ZM3 14H10V21H3ZM14 14H21V21H14Z"),
    LIST("M3 6H6M10 6H21M3 12H6M10 12H21M3 18H6M10 18H21"),
    SEARCH("M4 10A7 7 0 1 0 18 10A7 7 0 1 0 4 10M16 15L22 21")
}
internal fun icon(sign: Sign) = StackPane(SVGPath().apply {
    content = sign.path
    fill = null
    strokeLineCap = StrokeLineCap.ROUND
    strokeLineJoin = StrokeLineJoin.ROUND
    styleClass.add("glyph")
    scaleX = 0.87
    scaleY = 0.87
}).apply { minWidth=22.0; minHeight=22.0 }

internal fun <T: Node> T.styled(vararg names: String): T = apply { styleClass.addAll(*names) }
internal fun <T: Region> T.grow(): T = apply { HBox.setHgrow(this, Priority.ALWAYS); maxWidth=Double.MAX_VALUE }
internal fun space() = Region().grow()
internal fun label(text: String, kind: String = "body") = Label(text).styled(kind)
internal fun row(vararg nodes: Node, gap: Double = 12.0) = HBox(gap,*nodes).apply { alignment = Pos.CENTER_LEFT }
internal fun column(vararg nodes: Node, gap: Double = 10.0) = VBox(gap,*nodes)
internal fun button(text: String, sign: Sign? = null, kind: String = "quiet", action: () -> Unit) =
    Button(text, sign?.let(::icon)).styled(kind).apply {
        minWidth = Region.USE_PREF_SIZE
        graphicTextGap = 8.0
        setOnAction { action() }
    }
internal fun tool(name: String, sign: Sign, action: () -> Unit) = button("",sign,"tool",action).apply {
    tooltip = Tooltip(name)
    accessibleText = name
}
internal fun Node.show(show: Boolean) { isVisible = show; isManaged = show }
internal fun Node.margin(top: Double, bottom: Double = 0.0) { VBox.setMargin(this, Insets(top,0.0,bottom,0.0)) }

internal fun emblem() = Canvas(222.0,142.0).apply {
    val g = graphicsContext2D
    fun color(hex: String) = Color.web(hex)
    fun spark(x: Double,y: Double,r: Double,hex: String) {
        g.fill = color(hex)
        g.fillPolygon(doubleArrayOf(x,x+r*.23,x+r,x+r*.23,x,x-r*.23,x-r,x-r*.23),
            doubleArrayOf(y-r,y-r*.23,y,y+r*.23,y+r,y+r*.23,y,y-r*.23),8)
    }
    g.save()
    g.translate(91.0,70.0)
    g.rotate(-13.0)
    g.fill=LinearGradient(0.0,0.1,1.0,1.0,true,CycleMethod.NO_CYCLE,
        javafx.scene.paint.Stop(0.0,color("#aa66fa")),javafx.scene.paint.Stop(0.53,color("#7456ef")),javafx.scene.paint.Stop(1.0,color("#4abff5")))
    g.fillRoundRect(-63.0,-43.0,126.0,86.0,30.0,30.0)
    g.fill=Color.WHITE
    g.fillPolygon(doubleArrayOf(-13.0,-13.0,16.0),doubleArrayOf(-18.0,18.0,0.0),3)
    g.restore()
    g.save()
    g.translate(157.0,84.0)
    g.rotate(11.0)
    g.fill=LinearGradient(0.0,0.0,1.0,1.0,true,CycleMethod.NO_CYCLE,
        javafx.scene.paint.Stop(0.0,color("#393954")), javafx.scene.paint.Stop(1.0,color("#202137")))
    g.fillRoundRect(-39.0,-39.0,78.0,78.0,30.0,30.0)
    g.stroke=color("#535270")
    g.lineWidth=1.6
    g.strokeRoundRect(-39.0,-39.0,78.0,78.0,30.0,30.0)
    g.stroke=color("#75f1d0")
    g.lineCap=StrokeLineCap.ROUND
    g.lineJoin=StrokeLineJoin.ROUND
    g.lineWidth=5.0
    g.strokeLine(0.0,-19.0,0.0,5.0)
    g.strokePolyline(doubleArrayOf(-10.0,0.0,10.0),doubleArrayOf(-4.0,6.0,-4.0),3)
    g.strokePolyline(doubleArrayOf(-17.0,-17.0,17.0,17.0),doubleArrayOf(10.0,17.0,17.0,10.0),4)
    g.restore()
    spark(178.0,23.0,10.0,"#88ebd4")
    spark(27.0,20.0,6.0,"#bc96ff")
    spark(16.0,107.0,8.0,"#8cb4f5")
}
