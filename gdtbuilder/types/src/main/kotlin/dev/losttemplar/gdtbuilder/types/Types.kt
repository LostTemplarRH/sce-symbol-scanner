package dev.losttemplar.gdtbuilder.types

interface TypeResolver {
    fun hasType(typeName: String): Boolean
    fun getDeclaration(typeName: String): TypeDeclaration?
}

enum class DependencyKind {
    MustBeDefined, MustBeDeclared,
}

class TypeDependency(val declaration: TypeDeclaration, val kind: DependencyKind)

sealed interface Type {
    fun resolve(typeResolver: TypeResolver)
    fun getDependencies(): Set<TypeDependency>
}

abstract class TypeBase : Type {
    override fun getDependencies(): Set<TypeDependency> = setOf()
}

class TypeReference(private val name: String, private var declaration: TypeDeclaration? = null) : TypeBase() {
    constructor(declaration: TypeDeclaration) : this(declaration.name, declaration)
    constructor(typeName: String) : this(typeName, null)

    override fun resolve(typeResolver: TypeResolver) {
        if (declaration == null) {
            declaration = typeResolver.getDeclaration(name) ?: throw RuntimeException("could not resolve '$name'")
        }
    }

    override fun getDependencies(): Set<TypeDependency> =
        setOf(TypeDependency(declaration!!, DependencyKind.MustBeDefined))

    fun getDeclaration(): TypeDeclaration = declaration!!

    override fun toString(): String = "TypeReference($name)"
}

sealed interface StructMember {
    val offset: UInt
    fun resolve(typeResolver: TypeResolver)
    fun getDependencies(): Set<TypeDependency>
}

class StructField(override val offset: UInt, val name: String, val type: Type) : StructMember {
    override fun resolve(typeResolver: TypeResolver) = type.resolve(typeResolver)
    override fun getDependencies(): Set<TypeDependency> = type.getDependencies()
}

class StructBitField(val bitOffset: UInt, val name: String, val type: Type, val width: UInt)
class StructBitFieldGroup(override val offset: UInt, val size: UInt, val bitFields: List<StructBitField>) :
    StructMember {
    override fun resolve(typeResolver: TypeResolver) = bitFields.forEach { it.type.resolve(typeResolver) }
    override fun getDependencies(): Set<TypeDependency> = setOf()
}

class StructAlignment(override val offset: UInt, val size: UInt) : StructMember {
    override fun resolve(typeResolver: TypeResolver) {}
    override fun getDependencies(): Set<TypeDependency> = setOf()
}

class StructType(fields: Collection<StructMember>, val alignment: UInt, val size: UInt) : TypeBase() {
    val fields = fields.toList()

    override fun resolve(typeResolver: TypeResolver) = fields.forEach { it.resolve(typeResolver) }
    override fun getDependencies(): Set<TypeDependency> = fields.flatMap { it.getDependencies() }.toSet()
    override fun toString(): String = "StructType(%d fields)".format(fields.count())
}

class ArrayType(val elementType: Type) : TypeBase() {
    override fun resolve(typeResolver: TypeResolver) {
        elementType.resolve(typeResolver)
    }

    override fun getDependencies(): Set<TypeDependency> = elementType.getDependencies()

    override fun toString(): String = "ArrayType($elementType)"
}

class ConstantArrayType(val elementType: Type, val length: UInt) : TypeBase() {
    override fun resolve(typeResolver: TypeResolver) {
        elementType.resolve(typeResolver)
    }

    override fun getDependencies(): Set<TypeDependency> = elementType.getDependencies()

    override fun toString(): String = "ArrayType($length, $elementType)"
}

data class EnumerationValue(val name: String, val value: Long)

class EnumerationType(values: Collection<EnumerationValue>, val underlyingType: IntegerType) : TypeBase() {
    val values = values.associateBy { it.name }.toMap()
    override fun resolve(typeResolver: TypeResolver) {}
    override fun toString(): String = "EnumerationType(%d, $underlyingType)".format(values.count())
}

class IntegerType(val width: UInt, val signed: Boolean) : TypeBase() {
    override fun resolve(typeResolver: TypeResolver) {}
    override fun toString(): String = "IntegerType($width, $signed)"
}

class FloatingPointType(val width: UInt) : TypeBase() {
    override fun resolve(typeResolver: TypeResolver) {}
    override fun toString(): String = "FloatingPointType($width)"
}

class BooleanType : TypeBase() {
    override fun resolve(typeResolver: TypeResolver) {}
    override fun toString(): String = "BooleanType()"
}

class VoidType : TypeBase() {
    override fun resolve(typeResolver: TypeResolver) {}
    override fun toString(): String = "VoidType()"
}

class PointerType(val pointedType: Type) : TypeBase() {
    override fun resolve(typeResolver: TypeResolver) {
        pointedType.resolve(typeResolver)
    }

    override fun getDependencies(): Set<TypeDependency> {
        if (pointedType is TypeReference) {
            if (pointedType.getDeclaration().canBeForwardDeclared()) {
                return setOf(TypeDependency(pointedType.getDeclaration(), DependencyKind.MustBeDeclared))
            }
        }
        return pointedType.getDependencies()
    }

    override fun toString(): String = "PointerType($pointedType)"
}

class FunctionParameter(val name: String, val type: Type)

class FunctionType(val returnType: Type, parameters: Collection<FunctionParameter>) : TypeBase() {
    val parameters = parameters.toList()

    override fun resolve(typeResolver: TypeResolver) {
        returnType.resolve(typeResolver)
        parameters.forEach { it.type.resolve(typeResolver) }
    }

    override fun getDependencies(): Set<TypeDependency> =
        returnType.getDependencies() + parameters.flatMap { it.type.getDependencies() }.toSet()

    override fun toString(): String = returnType.toString()
}

class TypeDeclaration(val name: String, val type: Type, val category: List<String>) {
    fun getDependencies(): Set<TypeDependency> = type.getDependencies()
    fun canBeForwardDeclared(): Boolean = type is StructType
}
