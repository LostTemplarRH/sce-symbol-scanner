package dev.losttemplar.gdtbuilder

import ghidra.program.model.data.*
import ghidra.program.model.data.Array
import ghidra.program.model.data.Enum
import ghidra.program.model.data.TypeDef
import hu.webarticum.treeprinter.TreeNode
import hu.webarticum.treeprinter.printer.listing.ListingTreePrinter
import hu.webarticum.treeprinter.text.AnsiFormat
import hu.webarticum.treeprinter.text.ConsoleText

class CategoryNode(val category: Category) : TreeNode {
    override fun content(): ConsoleText? = ConsoleText.of(category.name).format(AnsiFormat.GREEN)
    override fun children(): MutableList<TreeNode> {
        val categories = category.categories.sortedBy { it.name }.map { CategoryNode(it) }
        val dataTypes = category.dataTypes.sortedBy { it.name }.withIndex().map { makeNode(it.value, it.index) }
        return (dataTypes + categories).toMutableList()
    }
}

private fun makeNode(dataType: DataType, index: Int): TreeNode {
    return when (dataType) {
        is Structure -> StructDataTypeNode(dataType, index)
        is Enum -> EnumDataTypeNode(dataType, index)
        is TypeDef -> TypeDefTypeNode(dataType, index)
        else -> GenericDataTypeNode(dataType, index)
    }
}

abstract class DataTypeNode(val type: DataType, private val index: Int) : TreeNode {
    override fun content(): ConsoleText? {
        val name = getName()
        val kind = getTypeKind()
        val description = getDescription()
        val alignment = type.alignment
        val size = type.length
        return ConsoleText.of(name).concat(ConsoleText.of(": ")).concat(kind).concat(ConsoleText.of("\n"))
            .concat("Size: %d Alignment: %d".format(size, alignment)).concat("\n").concat(description)
    }

    override fun children(): MutableList<TreeNode> = mutableListOf()

    abstract fun getName(): String
    abstract fun getDescription(): ConsoleText

    private fun getTypeKind(): ConsoleText {
        return when (type) {
            is Pointer -> ConsoleText.of("pointer").format(AnsiFormat.BRIGHT_CYAN)
            is Array -> ConsoleText.of("array").format(AnsiFormat.BRIGHT_CYAN)
            is Structure -> ConsoleText.of("structure").format(AnsiFormat.BRIGHT_GREEN)
            is Enum -> ConsoleText.of("enum").format(AnsiFormat.BRIGHT_BLUE)
            is TypeDef -> ConsoleText.of("typedef").format(AnsiFormat.BRIGHT_MAGENTA)
            is AbstractIntegerDataType -> ConsoleText.of("integer")
            is VoidDataType -> ConsoleText.of("void")
            is FunctionDefinition -> ConsoleText.of("function").format(AnsiFormat.BRIGHT_YELLOW)
            else -> ConsoleText.of("unknown").format(AnsiFormat.BRIGHT_RED)
        }
    }
}

class TypeDefTypeNode(val typeDef: TypeDef, index: Int) : DataTypeNode(typeDef, index) {
    override fun getName(): String = type.name
    override fun getDescription(): ConsoleText {
        val baseType = typeDef.baseDataType.pathName
        return ConsoleText.of("  => ").concat(ConsoleText.of(baseType))
    }
}

class GenericDataTypeNode(type: DataType, index: Int) : DataTypeNode(type, index) {
    override fun getName(): String = type.name
    override fun getDescription(): ConsoleText = ConsoleText.of(type.toString())
}

class EnumDataTypeNode(val enum: Enum, index: Int) : DataTypeNode(enum, index) {
    override fun getName(): String = enum.name
    override fun getDescription(): ConsoleText {
        val values = enum.names.toList() zip enum.values.toList()
        val lines = "\n  " + values.joinToString("\n  ") { "%s = %d".format(it.first, it.second) }
        return ConsoleText.of("Values:").concat(ConsoleText.of(lines))
    }
}

class StructDataTypeNode(val struct: Structure, index: Int) : DataTypeNode(struct, index) {
    override fun getName() = struct.displayName
    override fun getDescription(): ConsoleText {
        val components = struct.components
        val lines = if (components.isNotEmpty()) {
            val maxTypeNameLength =
                components.maxOf { it.dataType.pathName.length }
            val maxFieldNameLength = components.maxOf { it.fieldName?.length ?: 0 }
            val maxOffset = components.maxOf { it.offset }.toString().length
            //val maxSize = components.maxOf { it.length }.toString().length
            "\n  " + components.joinToString("\n  ") {
                "[%${maxOffset}d] %-${maxTypeNameLength}s %-${maxFieldNameLength}s %s".format(
                    it.offset,
                    it.dataType.pathName,
                    it.fieldName,
                    if (it.comment == null) "" else "// %s".format(it.comment)
                )
            }
        } else {
            ""
        }
        return ConsoleText.of("Fields:").concat(ConsoleText.of(lines))
    }
}

class GdtLister(val dtm: DataTypeManager) {
    fun execute() {
        val organization = dtm.dataOrganization
        println("short: %d".format(organization.shortSize))
        println("int: %d".format(organization.integerSize))
        println("long: %d".format(organization.longSize))
        println("longlong: %d".format(organization.longLongSize))

        val printer = ListingTreePrinter()
        val root = CategoryNode(dtm.rootCategory)
        printer.print(root)
    }
}
