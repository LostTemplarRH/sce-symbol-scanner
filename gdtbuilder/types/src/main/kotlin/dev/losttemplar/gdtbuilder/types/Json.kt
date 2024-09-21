package dev.losttemplar.gdtbuilder.types

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.io.InputStream

private const val TYPEREF_NAME = "typeref"
private const val INTEGER_NAME = "integer"
private const val ARRAY_NAME = "array"
private const val CONSTANT_ARRAY_NAME = "constantarray"
private const val FLOATING_POINT_NAME = "floatingpoint"
private const val POINTER_NAME = "pointer"
private const val FUNCTION_NAME = "function"
private const val ENUMERATION_NAME = "enumeration"
private const val STRUCTURE_NAME = "struct"
private const val BOOLEAN_NAME = "boolean"
private const val VOID_NAME = "void"

@Serializable
enum class JsonTypeKind {
    @JsonNames(TYPEREF_NAME)
    REFERENCE,

    @JsonNames(POINTER_NAME)
    POINTER,

    @JsonNames(FUNCTION_NAME)
    FUNCTION,

    @JsonNames(STRUCTURE_NAME)
    STRUCT,

    @JsonNames(ENUMERATION_NAME)
    ENUMERATION,

    @JsonNames(INTEGER_NAME)
    INTEGER,

    @JsonNames(BOOLEAN_NAME)
    BOOLEAN,

    @JsonNames(FLOATING_POINT_NAME)
    FLOATING_POINT,

    @JsonNames(VOID_NAME)
    VOID,

    @JsonNames(ARRAY_NAME)
    ARRAY,

    @JsonNames(CONSTANT_ARRAY_NAME)
    CONSTANT_ARRAY,
}

@Serializable(with = JsonTypeSerializer::class)
sealed class JsonType {
    abstract val kind: JsonTypeKind
    abstract fun toType(): Type
}

@Serializable
abstract class JsonQualifiedType : JsonType() {
    var qualifications: List<String> = listOf()
}

@Serializable
class JsonReferencedType(@SerialName("name") val typeName: String) : JsonQualifiedType() {
    override val kind = JsonTypeKind.REFERENCE
    override fun toType(): TypeReference {
        return TypeReference(typeName)
    }
}

@Serializable
class JsonPointerType(val type: JsonType) : JsonQualifiedType() {
    override val kind = JsonTypeKind.POINTER
    override fun toType(): Type {
        return PointerType(type.toType())
    }
}

@Serializable
class JsonArrayType(val type: JsonType) : JsonQualifiedType() {
    override val kind = JsonTypeKind.ARRAY
    override fun toType(): ArrayType {
        return ArrayType(type.toType())
    }
}

@Serializable
class JsonConstantArrayType(val type: JsonType, val size: UInt) : JsonQualifiedType() {
    override val kind = JsonTypeKind.CONSTANT_ARRAY
    override fun toType(): ConstantArrayType {
        return ConstantArrayType(type.toType(), size)
    }
}

private const val ALIGNMENT_NAME = "alignment"
private const val BITFIELD_NAME = "bitfield"
private const val FIELD_NAME = "field"

@Serializable
enum class JsonStructMemberKind {
    @JsonNames(BITFIELD_NAME)
    BITFIELD,

    @JsonNames(FIELD_NAME)
    FIELD,

    @JsonNames(ALIGNMENT_NAME)
    ALIGNMENT,
}

@Serializable(with = JsonStructMemberSerializer::class)
sealed class JsonStructMember {
    abstract val kind: JsonStructMemberKind
    abstract fun toMember(): StructMember
}

@Serializable
data class JsonStructField(val offset: UInt, val name: String, val type: JsonType) : JsonStructMember() {
    override val kind = JsonStructMemberKind.FIELD
    override fun toMember(): StructMember = StructField(offset, name, type.toType())
}

@Serializable
data class JsonStructAlignment(val offset: UInt, val size: UInt) : JsonStructMember() {
    override val kind = JsonStructMemberKind.ALIGNMENT
    override fun toMember(): StructMember = StructAlignment(offset, size)
}

@Serializable
data class JsonStructBitField(val offset: UInt, val name: String, val type: JsonType, val width: UInt) {
    fun toBitField(): StructBitField = StructBitField(offset, name, type.toType(), width)
}

@Serializable
data class JsonStructBitFieldGroup(val offset: UInt, val size: UInt, val fields: List<JsonStructBitField>) :
    JsonStructMember() {
    override val kind = JsonStructMemberKind.BITFIELD
    override fun toMember(): StructMember = StructBitFieldGroup(offset, size, fields.map { it.toBitField() }.toList())
}

@Serializable
class JsonStructType(val fields: List<JsonStructMember>, val alignment: UInt, val size: UInt) : JsonQualifiedType() {
    override val kind = JsonTypeKind.STRUCT
    override fun toType(): Type {
        val fields = this.fields.map { it.toMember() }
        return StructType(fields, alignment, size)
    }
}

@Serializable
data class JsonFunctionParameter(val name: String, val type: JsonType)

@Serializable
class JsonFunctionType(@JsonNames("return") val returnType: JsonType, val parameters: List<JsonFunctionParameter>) :
    JsonType() {
    override val kind = JsonTypeKind.FUNCTION
    override fun toType(): Type {
        val parameters = this.parameters.map { FunctionParameter(it.name, it.type.toType()) }
        return FunctionType(returnType.toType(), parameters)
    }
}

@Serializable
class JsonEnumerationType(
    val values: Map<String, Long>,
    @JsonNames("underlying_type") val underlyingType: JsonIntegerType
) : JsonQualifiedType() {
    override val kind = JsonTypeKind.ENUMERATION
    override fun toType(): Type {
        val values = this.values.map { EnumerationValue(it.key, it.value) }
        return EnumerationType(values, underlyingType.toType())
    }
}

@Serializable
class JsonIntegerType(val width: UInt, val signed: Boolean) : JsonQualifiedType() {
    override val kind = JsonTypeKind.INTEGER
    override fun toType(): IntegerType {
        return IntegerType(width, signed)
    }
}

@Serializable
class JsonFloatingPointType(val width: UInt) : JsonQualifiedType() {
    override val kind = JsonTypeKind.FLOATING_POINT
    override fun toType(): FloatingPointType {
        return FloatingPointType(width)
    }
}

@Serializable
class JsonVoidType : JsonQualifiedType() {
    override val kind = JsonTypeKind.VOID
    override fun toType(): VoidType {
        return VoidType()
    }
}

@Serializable
class JsonBooleanType : JsonQualifiedType() {
    override val kind = JsonTypeKind.BOOLEAN
    override fun toType(): BooleanType {
        return BooleanType()
    }
}

object JsonTypeSerializer : JsonContentPolymorphicSerializer<JsonType>(JsonType::class) {
    override fun selectDeserializer(element: JsonElement): DeserializationStrategy<JsonType> {
        return when (val kind = element.jsonObject["kind"]?.jsonPrimitive?.content) {
            TYPEREF_NAME -> JsonReferencedType.serializer()
            INTEGER_NAME -> JsonIntegerType.serializer()
            ARRAY_NAME -> JsonArrayType.serializer()
            CONSTANT_ARRAY_NAME -> JsonConstantArrayType.serializer()
            FLOATING_POINT_NAME -> JsonFloatingPointType.serializer()
            POINTER_NAME -> JsonPointerType.serializer()
            FUNCTION_NAME -> JsonFunctionType.serializer()
            ENUMERATION_NAME -> JsonEnumerationType.serializer()
            STRUCTURE_NAME -> JsonStructType.serializer()
            BOOLEAN_NAME -> JsonBooleanType.serializer()
            VOID_NAME -> JsonVoidType.serializer()
            else -> throw IllegalArgumentException("Unknown type $kind")
        }

    }
}

object JsonStructMemberSerializer : JsonContentPolymorphicSerializer<JsonStructMember>(JsonStructMember::class) {
    override fun selectDeserializer(element: JsonElement): DeserializationStrategy<JsonStructMember> {
        return when (val kind = element.jsonObject["kind"]?.jsonPrimitive?.content) {
            FIELD_NAME -> JsonStructField.serializer()
            BITFIELD_NAME -> JsonStructBitFieldGroup.serializer()
            ALIGNMENT_NAME -> JsonStructAlignment.serializer()
            else -> throw IllegalArgumentException("Unknown struct member kind $kind")
        }
    }
}

@Serializable
class JsonTypeDeclaration(val name: String, val type: JsonType, val category: List<String>) {
    fun toTypeDeclaration(): TypeDeclaration = TypeDeclaration(name, type.toType(), category)
}

class ParsingResolver(declarations: Collection<TypeDeclaration>) : TypeResolver {
    private val declarations = declarations.associateBy { it.name }.toMap()
    override fun hasType(typeName: String): Boolean = declarations.contains(typeName)
    override fun getDeclaration(typeName: String): TypeDeclaration? = declarations[typeName]

    fun resolve(): TypeScope {
        for ((name, declaration) in declarations) {
            declaration.type.resolve(this)
        }
        return TypeScope(declarations.values)
    }
}

fun decodeJsonFromString(json: String): TypeScope {
    val declarations = Json.decodeFromString<List<JsonTypeDeclaration>>(json).map { it.toTypeDeclaration() }
    val resolver = ParsingResolver(declarations)
    return resolver.resolve()
}

fun decodeJsonFromStream(json: InputStream): TypeScope {
    val declarations = Json.decodeFromStream<List<JsonTypeDeclaration>>(json).map { it.toTypeDeclaration() }
    val resolver = ParsingResolver(declarations)
    return resolver.resolve()
}
