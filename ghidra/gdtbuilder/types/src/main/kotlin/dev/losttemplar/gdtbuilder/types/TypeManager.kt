package dev.losttemplar.gdtbuilder.types


class TypeScope(declarations: Collection<TypeDeclaration>) : TypeResolver {
    val declarations: Map<String, TypeDeclaration>

    init {
        this.declarations = declarations.associateBy { it.name }.toMap()
    }

    override fun hasType(typeName: String): Boolean = declarations.contains(typeName)
    override fun getDeclaration(typeName: String): TypeDeclaration? = declarations[typeName]
}

interface DeclarationConsumer {
    fun declare(declaration: TypeDeclaration)
    fun define(declaration: TypeDeclaration)
}

class TypeManager(val top: TypeScope) : TypeResolver {
    fun applyDeclarations(consumer: DeclarationConsumer) {
        val sorter = TopologicalSorter(top.declarations.values)
        sorter.sort(consumer)
    }

    override fun hasType(typeName: String): Boolean = top.hasType(typeName)
    override fun getDeclaration(typeName: String): TypeDeclaration? = top.getDeclaration(typeName)
}
