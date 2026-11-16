Fixtures for M4Test: `<name>.dot` was rendered on the Pixel 6a by the real libbasicly-gv.so (Graphviz 16.1.1, the
APK's own build) with `am start ... --es dot_file fx-<name>.dot`; `<name>.xdot` is the xdot file the app saved
next to it (`out/<ts>-<n>.xdot`), byte for byte; `<name>.expect` is the labels the drawing must contain (one per
line, compared as a multiset). html-label: Graphviz is built without expat, so the HTML label falls back to the
node name (Graphviz warns "Not built with libexpat"). Regenerate with tests/device-m4.sh --fixtures.
