/* config.h -- Graphviz 16.1.1 for basicly's APK (arm64-v8a, Android API 33 / bionic), written by hand.
 *
 * Replaces the autotools-generated config.h: running Graphviz's ./configure would run hundreds of compile
 * probes on the Pi (the build rule is that nothing compiles there), and every answer is known for bionic.
 * Only the macros the compiled sources actually test are set (grep of lib/{cdt,cgraph,common,gvc,pathplan,
 * xdot,label,pack,dotgen,util} and plugin/{core,dot_layout} against config.h.in); everything else in
 * config.h.in is left undefined ON PURPOSE. See android/README.md "M4", "Graphviz build options".
 */
#pragma once

#include "graphviz_version.h"   /* PACKAGE_VERSION, GVPLUGIN_VERSION, GVPLUGIN_CONFIG_FILE (the tarball's own) */

/* bionic has these */
#define HAVE_DRAND48 1
#define HAVE_SETENV 1
#define HAVE_SYS_MMAN_H 1
#define HAVE_MEMRCHR 1
#define HAVE_DL_ITERATE_PHDR 1
#define WITH_CGRAPH 1

/* configure's default (only used by usershape sizing, which file loading being off makes unreachable) */
#define DEFAULT_DPI 96

/* Only referenced by gvconfig_libdir(), which nothing calls without ENABLE_LTDL. Points nowhere on purpose. */
#define GVLIBDIR "/nonexistent/basicly-no-graphviz-plugins"

/* Deliberately NOT defined (each one would pull in a dependency or a code path basicly does not want):
 *   ENABLE_LTDL   no dlopen'd plugins, no config8 file: core + dot_layout are builtins (lt_preloaded_symbols)
 *   HAVE_EXPAT    no expat: HTML-like labels (label=<...>) are NOT parsed (htmllex.c warns "Not built with
 *                 libexpat" and the label falls back to its plain text). This also means an HTML <IMG SRC=...>
 *                 can never reach the image loader
 *   HAVE_LIBZ     no zlib: only the compressed output formats (svgz ...) need it
 *   ORTHO         no lib/ortho: splines=ortho falls back to the default splines (with a warning). ortho is the
 *                 slowest, least robust router and nothing on a 320x240 diagram needs it
 *   HAVE_GTS, HAVE_GDLIB, HAVE_PANGOCAIRO, HAVE_WEBP, HAVE_DEVIL, HAVE_POPPLER, HAVE_TCL, HAVE_QUARTZ ...
 *                 none of those libraries is built or linked
 *   SFDP, IPSEPCOLA, DIGCOLA  neato/fdp/sfdp are not built
 */
