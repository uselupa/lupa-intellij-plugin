# Lupa for IntelliJ IDEA

Right-click a line of Java code and see what the running application has in its variables there.

Status: early version. Checked here against stand-ins for the IDE's interfaces, not against the IDE itself. Build it with a JDK 21 and Gradle 8.5 or newer:

    gradle buildPlugin      # the plugin zip lands in build/distributions
    gradle runIde           # opens a test IDE with the plugin installed

Then, in the IDE: Settings | Tools | Lupa (server address, your name and password or an access token,
the application's name).

- Watch a line: right-click the line, or right-click next to its line number, and choose Watch with Lupa.
- Watch a block: select several lines and choose Watch with Lupa. They become one watch that reports at
  every line of the block as it runs, so the path the code took can be read line by line. At most 60 lines.
- Catch errors: right-click inside a class and choose Catch Errors in This Class with Lupa.
- A watched line gets a mark next to its line number; a block also gets a stripe beside its lines. Hover for its status; click the mark to stop the watch.
- The Lupa tool window at the bottom follows the same design as the web screen. On the left, the
  watches: Mine, Everyone or This file, with a search and a count of the rest; "Errors" on top
  narrows the list to error watches. In the middle, the runs of the chosen watch: grouped by the
  path they took, each with a strip that shows which lines ran, or the latest 200 one by one. On
  the right, what the chosen run changed, line by line.
- Choosing a run lays it over the code in the editor: the lines that ran are tinted and joined by
  a path beside the line numbers, each value sits in a pill at the end of the line that set it,
  and the line where a value changed once more is highlighted. Nothing in the file is changed.
- If the open file is another version than the one that is running, a warning says where the
  method really is.

What it does not do yet: conditions, limits, Kotlin files. Use the web screen for those.
