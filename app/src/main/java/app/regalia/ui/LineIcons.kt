package app.regalia.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

// One optical weight across the deck, the navigation bar and the mini-player.
private fun symbol(name: String, data: String, filled: Boolean=false, weight: Float=1.65f): ImageVector {
    val ink=SolidColor(Color.Black)
    return ImageVector.Builder("Regalia.$name",24.dp,24.dp,24f,24f).apply {
        addPath(pathData=PathParser().parsePathString(data).toNodes(),
            fill=if(filled) ink else null,stroke=if(filled) null else ink,
            strokeLineWidth=weight,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
    }.build()
}

internal object LineIcons {
    val search=symbol("Search","M18,10.5 A7.5,7.5 0,1 1,3 10.5 A7.5,7.5 0,1 1,18 10.5 M16,16 L21.2,21.2")
    val home=symbol("Home","M3.3,9.5 L12,2.7 L20.7,9.5 V20.8 H14.6 V14 H9.4 V20.8 H3.3 Z")
    val library=symbol("Library","M4,3.8 V20.2 M10.3,3.8 V20.2 M16,4.2 L20.5,19.8",weight=1.9f)
    val sliders=symbol("Tune","M3,7 H7 M12,7 H21 M3,17 H12 M17,17 H21 M12,7 A2.45,2.45 0,1 1,7.1 7 A2.45,2.45 0,1 1,12 7 M16.9,17 A2.45,2.45 0,1 1,12 17 A2.45,2.45 0,1 1,16.9 17")
    val history=symbol("History","M3,4 V9 H8 M3.1,8.8 A9.1,9.1 0,1 1,4.1 17 M12,6.8 V12 L15.6,14.4")
    val shuffle=symbol("Shuffle","M2.8,6 H4.6 C10,6 13.2,18 18.5,18 H21 M17.8,14.8 L21,18 L17.8,21.2 M2.8,18 H4.6 C7.2,18 8.3,15.9 9.8,13.8 M14.2,9.6 C15.8,7.3 16.7,6 18.6,6 H21 M17.8,2.8 L21,6 L17.8,9.2")
    val repeat=symbol("Repeat","M3,12 V9 Q3,5.5 6.5,5.5 H20.5 M17.5,2.5 L20.5,5.5 L17.5,8.5 M21,12 V15 Q21,18.5 17.5,18.5 H3.5 M6.5,15.5 L3.5,18.5 L6.5,21.5")
    val next=symbol("SkipNext","M5.5,4.9 L16,12 L5.5,19.1 Z M18.5,5 V19",weight=1.9f)
    val previous=symbol("SkipPrevious","M18.5,4.9 L8,12 L18.5,19.1 Z M5.5,5 V19",weight=1.9f)
    val play=symbol("PlayArrow","M6.7,4.2 Q6.7,3.15 7.65,3.72 L20.1,11.38 Q21,12 20.1,12.62 L7.65,20.28 Q6.7,20.85 6.7,19.8 Z",true)
    val pause=symbol("Pause","M5.8,4 H9.65 V20 H5.8 Z M14.35,4 H18.2 V20 H14.35 Z",true)
    private const val heartPath="M12,20.9 C10.4,19.5 2.5,14.3 2.5,8.7 C2.5,3.15 9,1.3 12,6.4 C15,1.3 21.5,3.15 21.5,8.7 C21.5,14.3 13.6,19.5 12,20.9 Z"
    val heart=symbol("FavoriteBorder",heartPath)
    val liked=symbol("Favorite",heartPath,true)
    val down=symbol("KeyboardArrowDown","M5.4,9 L12,15.6 L18.6,9",weight=1.85f)
    val add=symbol("AddCircleOutline","M21.5,12 A9.5,9.5 0,1 1,2.5 12 A9.5,9.5 0,1 1,21.5 12 M12,7.7 V16.3 M7.7,12 H16.3")
    val download=symbol("Download","M12,2.8 V15.5 M6.5,10 L12,15.5 L17.5,10 M3.8,18 V20 Q3.8,21 4.8,21 H19.2 Q20.2,21 20.2,20 V18")
    val lyrics=symbol("Lyrics","M10,4 H5 Q3,4 3,6 V20 L7,16 H14 Q16,16 16,14 V13 M7,8 H11 M7,11.4 H10 M19,8.8 A2.45,2.1 0,1 1,14.1 8.8 A2.45,2.1 0,1 1,19 8.8 M19,8.8 V2.5 L22,3.3")
    val queue=symbol("QueueMusic","M2.7,5.5 H14 M2.7,10.5 H12 M2.7,15.5 H8 M17.9,17.4 A3.4,2.9 0,1 1,11.1 17.4 A3.4,2.9 0,1 1,17.9 17.4 M17.9,17.4 V5.1 L21.8,6.3")
    val night=symbol("Bedtime","M20.9,15 A9.3,9.3 0,0 1,9 3.1 A9.3,9.3 0,1 0,20.9 15 Z")
    val eq=symbol("GraphicEq","M3,10 V14 M7.5,6.5 V17.5 M12,3 V21 M16.5,8 V16 M21,10 V14",weight=1.8f)
    private val stack=symbol("LibraryMusic","M4,6.8 V19.5 Q4,20 4.5,20 H17.5 M7.5,3.8 H20 V16.5 H7.5 Z M15.2,7 V12 M15.2,12 A1.9,1.7 0,1 1,11.4 12 A1.9,1.7 0,1 1,15.2 12 M15.2,7 L17,7.6")
    private val more=symbol("MoreHoriz","M4.6,12 H4.64 M12,12 H12.04 M19.4,12 H19.44",weight=3.1f)
    private val moreVert=symbol("MoreVert","M12,4.6 V4.64 M12,12 V12.04 M12,19.4 V19.44",weight=3.1f)
    private val byName by lazy {
        listOf(search,home,library,sliders,history,shuffle,repeat,next,previous,play,pause,heart,liked,down,add,
            download,lyrics,queue,night,eq,stack,more,moreVert).associateBy { it.name.substringAfterLast('.') }
    }
    fun resolve(icon: ImageVector)=byName[icon.name.substringAfterLast('.')] ?: icon
}
