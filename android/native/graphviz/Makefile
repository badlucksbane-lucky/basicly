# Makefile -- libbasicly-gv.so: Graphviz 16.1.1 (dot layout + xdot output only) for basicly's APK, arm64-v8a.
#
# Driven by basicly/android/build.sh through cluster-build.sh ($BASICLY_CLUSTER_TOOLS), which runs
#   make CC="ccache ~/.cache/aurora-shims/clang" ...    (the shim is `exec distcc clang`)
# from the build dir, so every .c below is preprocessed on the Pi (native/front/clang + the NDK sysroot
# headers) and COMPILED ON A WORKER (Termux clang 21.1.8). The link runs on the Pi with the NDK's own clang.
#
# No configure step at all: config.h is written by hand (see it for every option left off), so not even a
# configure probe compiles on the Pi. The source list is Graphviz's own (lib/*/Makefile.am), limited to
# what `dot -Txdot` needs: cdt cgraph common gvc pathplan xdot label pack dotgen util + the core and
# dot_layout plugins as BUILTINS (lt_preloaded_symbols in basicly_gv.c). Not built: ortho, neato/fdp/sfdp/
# circo/twopi/osage/patchwork, gvpr, expr, every other plugin (cairo, pango, gd, gdk, rsvg, webp ...),
# libltdl, the command-line tools and the Tcl/Python/Java bindings.
#
#   make GV=<patched graphviz-16.1.1 tree> HERE=<this dir> [NDK=...] [API=33]
GV   ?= $(HOME)/src/graphviz-16.1.1
HERE ?= $(dir $(abspath $(lastword $(MAKEFILE_LIST))))
# build.sh passes GV=, HERE= and NDK= (from basicly/local.env); these are only the defaults
NDK  ?= $(HOME)/toolchains/android-ndk/toolchains/llvm/prebuilt/linux-aarch64
API  ?= 33
CC   ?= clang
LD    = $(NDK)/bin/clang
SO    = libbasicly-gv.so

# -target single-dash ON PURPOSE (distcc only recognises that form; see android-ndk.toolchain.cmake)
TGT    = -target aarch64-linux-android$(API) --sysroot=$(NDK)/sysroot
CFLAGS = $(TGT) -DANDROID -fPIC -O2 -g0 -std=gnu17 \
         -fdata-sections -ffunction-sections -funwind-tables -fstack-protector-strong \
         -D_FORTIFY_SOURCE=2 -Wformat -Werror=format-security -fvisibility=hidden \
         -DHAVE_CONFIG_H -DBASICLY_GV -D_GNU_SOURCE \
         -I$(HERE) -I$(GV) -I$(GV)/lib -I$(GV)/lib/common -I$(GV)/lib/gvc -I$(GV)/lib/cgraph -I$(GV)/lib/cdt \
         -I$(GV)/lib/pathplan -I$(GV)/lib/pack -I$(GV)/lib/label -I$(GV)/lib/xdot -I$(GV)/lib/dotgen \
         -Wno-unused-command-line-argument
LDFLAGS = $(TGT) -shared -Wl,-soname,$(SO) -Wl,--build-id=sha1 -Wl,--no-undefined -Wl,-z,relro -Wl,-z,now \
          -Wl,-z,noexecstack -Wl,-z,max-page-size=16384 -Wl,--gc-sections

CDT      = dtclose dtdisc dtextract dtflatten dthash dtmethod dtopen dtrenew dtrestore dtsize dtstat dtstrhash \
           dttree dtview dtwalk
CGRAPH   = acyclic agerror apply attr edge graph grammar id imap ingraphs io node node_induce obj rec refstr \
           scan subg tred unflatten utils write
COMMON   = arrows colxlate ellipse textspan textspan_lut args globals htmllex htmlparse htmltable input \
           pointset postproc routespl splines psusershape timing labels ns shapes utils geom taper output emit
GVC      = gvrender gvlayout gvdevice gvloadimage gvcontext gvjobs gvevent gvplugin gvconfig gvtool_tred \
           gvtextlayout gvusershape gvc
PATHPLAN = cvt inpoly route shortest shortestpth solvers triang util visibility
XDOT     = xdot
LABEL    = xlabels index node rectangle split.q
PACK     = ccomps pack
DOTGEN   = acyclic class1 class2 cluster compound conc decomp fastgr flat dotinit mincross position rank \
           sameport dotsplines aspect
UTIL     = arena base64 gv_find_me gv_fopen list random xml
CORE     = gvplugin_core gvrender_core_dot gvrender_core_json gvrender_core_fig gvrender_core_map \
           gvrender_core_ps gvrender_core_svg gvrender_core_tk gvrender_core_pov gvrender_core_pic gvloadimage_core
DOTLAY   = gvplugin_dot_layout gvlayout_dot_layout

SRCS = $(CDT:%=lib/cdt/%.c) $(CGRAPH:%=lib/cgraph/%.c) $(COMMON:%=lib/common/%.c) $(GVC:%=lib/gvc/%.c) \
       $(PATHPLAN:%=lib/pathplan/%.c) $(XDOT:%=lib/xdot/%.c) $(LABEL:%=lib/label/%.c) $(PACK:%=lib/pack/%.c) \
       $(DOTGEN:%=lib/dotgen/%.c) $(UTIL:%=lib/util/%.c) $(CORE:%=plugin/core/%.c) \
       $(DOTLAY:%=plugin/dot_layout/%.c)
OBJS = $(SRCS:%.c=obj/%.o) obj/basicly_gv.o

all: $(SO)

$(SO): $(OBJS)
	$(LD) $(LDFLAGS) -o $@ $(OBJS) -lm

obj/%.o: $(GV)/%.c $(HERE)/config.h
	@mkdir -p $(dir $@)
	$(CC) $(CFLAGS) -c $< -o $@

obj/basicly_gv.o: $(HERE)/basicly_gv.c $(HERE)/config.h
	@mkdir -p $(dir $@)
	$(CC) $(CFLAGS) -c $< -o $@

clean:
	rm -rf obj $(SO)

.PHONY: all clean
