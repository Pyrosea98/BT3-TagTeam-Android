# Nightly Android 590

El APK de distribución para ARM64 lleva el código 590 y la versión 0.5-alpha-nightly.590. El certificado de distribución es el mismo que en la versión 589. Consulta la identidad del motor, del APK y de las unidades verificadas en [provenance.json](provenance.json).

## Fuentes del lanzador

El árbol android contiene los 73 archivos Java y Kotlin del lanzador, sus recursos y su configuración Gradle. Las rutas de construcción se han hecho relativas a este árbol. Para seleccionar la versión del lanzador se usaron DR_VERSION_CODE=590 y DR_VERSION_NAME=0.5-alpha-nightly.590 con PORT_RELEASE 138. Las claves de firma son externas.

NightData.kt consume el plan de archivos de la entrega. ImportedBank.kt consulta en modo de solo lectura PAK3US2.AFS cuando falta un origen individual de pzs3us2. Se verifica la longitud y se acota cada lectura antes de comprobar el resultado por SHA-256. La instalación conserva la preferencia por los archivos sueltos del usuario.

## Cambios nativos de Android

Esta carpeta recoge cambios de fuente del motor ARM64 sobre la acumulada de Android. Los archivos .i.diff son diferencias sobre unidades preprocesadas específicas de cada etapa. El registro de huellas identifica los insumos del enlace incremental. Las referencias al directorio temporal de generación se muestran relativas.

- ground, surface, terrain y ki documentan la superficie, lava, cráteres, cámara y efectos. height.diff ajusta la llamada nativa de carga. 
- r36 contiene las adaptaciones de los finales, nova.cpp y las correcciones del selector y de animación. r36b contiene las conexiones posteriores de cámara, acción y choque. wide.diff corresponde a la aritmética del motor.
- roster documenta las formas, el selector y las asistencias. reaction recoge el retorno de los umbrales clásicos.

Los parches son referencias de integración sobre fuentes intermedias. No se ha comprobado una reconstrucción autónoma del APK desde esta etiqueta. Para construir el juego completo se necesitan además el entorno de generación nativo, los recursos procesados y el empaquetado de distribución. Se excluyen la imagen del juego, los datos de usuario y los materiales privados. Para jugar usa el APK de la publicación y tu propia imagen compatible.

El trabajo de Android deriva de dfdx047, Tenkaichi3Decomp y los equipos y colaboradores acreditados en el proyecto. Gracias a Jose Luis (@Nigh061tmare) y a los autores de los mods integrados. Se mantienen los avisos de licencia del repositorio.

Gracias a Jose Luis (@Nigh061tmare) por sus aportes de Mega Roster y los recursos integrados, a Titankiller68 por los renders, a dfdx047 y a los equipos de Tenkaichi3Decomp, Dragon Rage, Tag Team y Power Scale, y a los colaboradores acreditados dentro del juego.

Gracias también a los equipos Beta 8, Beta 2.5, Multiverse Tribute, Super Expansion y What If, a Kinnikuchu, Burichan (@dbnewhope) por New Hope, Darkows, Poisson Labo, Reenko por Kakumei, PRODIGYBT3, Tenkaichi3-PAL-Online, BT4decomp y Neon.
