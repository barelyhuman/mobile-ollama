package com.barelyhuman.kamal.assistant

/** A side-effecting tool that records instead of touching disk. */
class FakeWrite(val written: MutableMap<String, String> = mutableMapOf()) : Tool {
    override val name = "write_file"
    override val description = "Write a file."
    override val readOnly = false
    override val params = listOf(
        Param("path", ParamType.STRING, "File path."),
        Param("content", ParamType.STRING, "File content."),
    )
    override suspend fun execute(args: Args): ToolResult {
        written[args.string("path")] = args.string("content")
        return ToolResult("wrote ${args.string("path")}")
    }
}

/** Stands in for web_search: returns canned page content and is not read-only, like the real one. */
class FakeWeb : Tool {
    override val name = "web_search"
    override val description = "Search the web."
    override val readOnly = false
    override val params = listOf(Param("query", ParamType.STRING, "Search query."))
    override suspend fun execute(args: Args) = ToolResult("T - https://t - data")
}

/** Declares the argument names the alias mapping is tested against. */
class FakeEdit : Tool {
    override val name = "edit_file"
    override val description = "Edit a file."
    override val readOnly = false
    override val params = listOf(
        Param("path", ParamType.STRING, ""),
        Param("old_string", ParamType.STRING, ""),
        Param("new_string", ParamType.STRING, ""),
    )
    override suspend fun execute(args: Args) = ToolResult("ok")
}
