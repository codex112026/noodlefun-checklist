package at.noodlefun.checklist.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

// Standard action controls: consistent minimum visual/touch height and corner
// geometry. Text actions retain semantic emphasis and can grow for translations.
private val actionShape=RoundedCornerShape(12.dp)
@Composable internal fun NfButton(onClick:()->Unit,modifier:Modifier=Modifier,enabled:Boolean=true,
 colors:ButtonColors=ButtonDefaults.buttonColors(),contentPadding:PaddingValues=ButtonDefaults.ContentPadding,
 content:@Composable RowScope.()->Unit){
 Button(onClick=onClick,modifier=modifier.heightIn(min=48.dp),enabled=enabled,shape=actionShape,colors=colors,contentPadding=contentPadding,content=content)
}
@Composable internal fun NfOutlinedButton(onClick:()->Unit,modifier:Modifier=Modifier,enabled:Boolean=true,
 border:BorderStroke?=ButtonDefaults.outlinedButtonBorder,contentPadding:PaddingValues=ButtonDefaults.ContentPadding,
 content:@Composable RowScope.()->Unit){
 OutlinedButton(onClick=onClick,modifier=modifier.heightIn(min=48.dp),enabled=enabled,shape=actionShape,border=border,contentPadding=contentPadding,content=content)
}
@Composable internal fun NfTextButton(onClick:()->Unit,modifier:Modifier=Modifier,enabled:Boolean=true,
 contentPadding:PaddingValues=ButtonDefaults.TextButtonContentPadding,content:@Composable RowScope.()->Unit){
 TextButton(onClick=onClick,modifier=modifier.heightIn(min=48.dp),enabled=enabled,shape=actionShape,contentPadding=contentPadding,content=content)
}
