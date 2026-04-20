package dev.losttemplar.gdtbuilder

import dev.losttemplar.gdtbuilder.types.*
import dev.losttemplar.gdtbuilder.types.PointerType
import ghidra.program.model.data.*
import org.apache.logging.log4j.LogManager

private class GdtBuilderConsumer(val dtm: DataTypeManager, val pointerSize: UInt = 4u) : DeclarationConsumer {
    val types = mutableMapOf<String, DataType>()
    private val logger = LogManager.getLogger()

    override fun declare(declaration: TypeDeclaration) {
        val category = getCategory(declaration)
        logger.debug(
            "Declare %s as type %s in category %s".format(
                declaration.name,
                declaration.type.toString(),
                category.toString()
            )
        )
        when (declaration.type) {
            is StructType -> declareStruct(declaration, category)
            else -> throw RuntimeException("type cannot be forward-declared")
        }
    }

    private fun declareStruct(declaration: TypeDeclaration, category: Category) {
        val dataType = StructureDataType(declaration.name, 0)
        types[declaration.name] = category.addDataType(dataType, DataTypeConflictHandler.REPLACE_HANDLER)
    }

    private fun getCategory(declaration: TypeDeclaration): Category {
        return dtm.createCategory(CategoryPath("/" + declaration.category.joinToString("/")));
    }

    override fun define(declaration: TypeDeclaration) {
        val category = getCategory(declaration)
        logger.debug(
            "Define %s as type %s in category %s".format(
                declaration.name,
                declaration.type.toString(),
                category.toString()
            )
        )
        when (declaration.type) {
            is StructType -> defineStruct(declaration, category)
            is IntegerType -> defineInteger(declaration, category)
            is EnumerationType -> defineEnumeration(declaration, category)
            is ArrayType -> defineArray(declaration, category)
            is ConstantArrayType -> defineConstantArray(declaration, category)
            is PointerType -> definePointer(declaration, category)
            is FunctionType -> defineFunctionType(declaration, category)
            is VoidType -> defineVoid(declaration, category)
            is BooleanType -> defineBoolean(declaration, category)
            is FloatingPointType -> defineFloatingPoint(declaration, category)
            is TypeReference -> defineAlias(declaration, category)
            else -> throw RuntimeException("type cannot be defined")
        }
    }

    private fun makeDataType(type: Type, category: Category): DataType {
        return when (type) {
            is TypeReference -> makeTypedefDataType(type, category)
            is PointerType -> makePointerDataType(type, category)
            is ConstantArrayType -> makeArrayDataType(type, category)
            is VoidType -> makeVoidDataType(type, category)
            else -> throw RuntimeException("type $type cannot appear here")
        }
    }

    private fun makeTypedefDataType(type: TypeReference, category: Category): DataType =
        types[type.getDeclaration().name]!!

    private fun makePointerDataType(type: PointerType, category: Category): DataType {
        val pointer = PointerDataType(makeDataType(type.pointedType, category), pointerSize.toInt())
        pointer.categoryPath = category.categoryPath
        return pointer
    }

    private fun makeArrayDataType(type: ConstantArrayType, category: Category): DataType {
        val array = ArrayDataType(makeDataType(type.elementType, category), type.length.toInt(), 0)
        array.categoryPath = category.categoryPath
        return array
    }

    private fun makeVoidDataType(type: VoidType, category: Category): DataType = VoidDataType.dataType.clone(dtm)

    private fun defineStruct(declaration: TypeDeclaration, category: Category) {
        val struct = declaration.type as StructType
        //l dataType = category.getDataType(declaration.name)
        val structure = StructureDataType(declaration.name, 0)
        struct.fields.forEach {
            when (it) {
                is StructField -> structure.add(makeDataType(it.type, category), it.name, "")
                is StructBitFieldGroup -> {
                    for (bitField in it.bitFields) {
                        structure.addBitField(
                            makeDataType(bitField.type, category),
                            bitField.width.toInt(),
                            bitField.name,
                            ""
                        )
                    }
                }
                is StructAlignment -> structure.add(makeAlignment(), it.size.toInt(), "", "")
            }
        }
        types[declaration.name] =
            category.addDataType(structure, DataTypeConflictHandler.REPLACE_EMPTY_STRUCTS_OR_RENAME_AND_ADD_HANDLER)
    }

    private fun makeAlignment(): AlignmentDataType = AlignmentDataType(dtm)

    private fun defineEnumeration(declaration: TypeDeclaration, category: Category) {
        val enum = declaration.type as EnumerationType
        val dataType = EnumDataType(declaration.name, enum.underlyingType.width.toInt())
        enum.values.forEach { dataType.add(it.key, it.value.value) }
        types[declaration.name] = category.addDataType(dataType, DataTypeConflictHandler.DEFAULT_HANDLER)
    }

    private fun defineArray(declaration: TypeDeclaration, category: Category) {
        val array = declaration.type as ArrayType
        val dataType = PointerDataType(makeDataType(array.elementType, category), pointerSize.toInt())
        types[declaration.name] = category.addDataType(dataType, DataTypeConflictHandler.REPLACE_HANDLER)
    }

    private fun definePointer(declaration: TypeDeclaration, category: Category) {
        val pointer = declaration.type as PointerType
        val dataType = if (pointer.pointedType is FunctionType) {
            val function = pointer.pointedType as FunctionType
            val signaturesCategory = category.createCategory("signatures")
            val functionDefinition =
                FunctionDefinitionDataType(signaturesCategory.categoryPath, declaration.name)
            functionDefinition.returnType = makeDataType(function.returnType, category)
            functionDefinition.setArguments(*makeFunctionParameters(function, signaturesCategory))
            //functionDefinition.arguments = makeFunctionParameters(function, signaturesCategory)
            TypedefDataType(declaration.name, PointerDataType(functionDefinition))

        } else {
            TypedefDataType(
                declaration.name,
                PointerDataType(makeDataType(pointer.pointedType, category), pointerSize.toInt())
            )
        }
        types[declaration.name] = category.addDataType(dataType, DataTypeConflictHandler.REPLACE_HANDLER)
    }

    private fun makeFunctionParameters(signature: FunctionType, category: Category): Array<ParameterDefinition> {
        return signature.parameters.map {
            ParameterDefinitionImpl(
                it.name, makeDataType(it.type, category), ""
            )
        }.toTypedArray()
    }

    private fun defineFunctionType(declaration: TypeDeclaration, category: Category) {
        val function = declaration.type as FunctionType
        val functionDefinition = FunctionDefinitionDataType(category.categoryPath, declaration.name)
        functionDefinition.returnType = makeDataType(function.returnType, category)
        functionDefinition.setArguments(*makeFunctionParameters(function, category))
        types[declaration.name] = category.addDataType(functionDefinition, DataTypeConflictHandler.REPLACE_HANDLER)
    }

    private fun defineConstantArray(declaration: TypeDeclaration, category: Category) {
        val array = declaration.type as ConstantArrayType
        val dataType = ArrayDataType(makeDataType(array.elementType, category), array.length.toInt(), 0)
        types[declaration.name] = category.addDataType(dataType, DataTypeConflictHandler.REPLACE_HANDLER)
    }

    private data class IntegerFormat(val isSigned: Boolean, val size: UInt, val ghidraClass: AbstractIntegerDataType)

    private val BUILTIN_INTEGERS =
        mapOf(
            "char" to IntegerFormat(true, dtm.dataOrganization.charSize.toUInt(), CharDataType.dataType),
            "uchar" to IntegerFormat(false, dtm.dataOrganization.charSize.toUInt(), CharDataType.dataType),
            "short" to IntegerFormat(true, dtm.dataOrganization.shortSize.toUInt(), ShortDataType.dataType),
            "ushort" to IntegerFormat(false, dtm.dataOrganization.shortSize.toUInt(), ShortDataType.dataType),
            "int" to IntegerFormat(true, dtm.dataOrganization.integerSize.toUInt(), IntegerDataType.dataType),
            "uint" to IntegerFormat(false, dtm.dataOrganization.integerSize.toUInt(), IntegerDataType.dataType),
            "long" to IntegerFormat(true, dtm.dataOrganization.longSize.toUInt(), LongDataType.dataType),
            "ulong" to IntegerFormat(false, dtm.dataOrganization.longSize.toUInt(), LongDataType.dataType),
            "longlong" to IntegerFormat(true, dtm.dataOrganization.longLongSize.toUInt(), LongLongDataType.dataType),
            "ulonglong" to IntegerFormat(false, dtm.dataOrganization.longLongSize.toUInt(), LongLongDataType.dataType),
        )

    private fun defineInteger(declaration: TypeDeclaration, category: Category) {
        var actualCategory = category
        val integer = declaration.type as IntegerType
        if (BUILTIN_INTEGERS.contains(declaration.name) && category.isRoot) {
            val builtin = BUILTIN_INTEGERS[declaration.name]!!
            if (integer.signed == builtin.isSigned && integer.width == builtin.size) {
                types[declaration.name] = builtin.ghidraClass.clone(dtm)
                return
            } else {
                actualCategory = category.createCategory("builtin")
            }
        }
        val integerDataType = if (integer.signed) {
            AbstractIntegerDataType.getSignedDataType(integer.width.toInt(), dtm)
        } else {
            AbstractIntegerDataType.getUnsignedDataType(integer.width.toInt(), dtm)
        }
        val dataType = TypedefDataType(declaration.name, integerDataType)
        types[declaration.name] = actualCategory.addDataType(dataType, DataTypeConflictHandler.REPLACE_HANDLER)
    }

    private data class FloatFormat(val size: UInt, val dataType: AbstractFloatDataType)

    private val BUILTIN_FLOATS =
        mapOf(
            "float" to FloatFormat(dtm.dataOrganization.floatSize.toUInt(), FloatDataType.dataType),
            "double" to FloatFormat(dtm.dataOrganization.doubleSize.toUInt(), DoubleDataType.dataType),
        )

    private fun defineFloatingPoint(declaration: TypeDeclaration, category: Category) {
        var actualCategory = category
        val float = declaration.type as FloatingPointType
        if (BUILTIN_FLOATS.contains(declaration.name) && category.isRoot) {
            val builtin = BUILTIN_FLOATS[declaration.name]!!
            if (float.width == builtin.size) {
                types[declaration.name] = builtin.dataType.clone(dtm)
                return
            } else {
                actualCategory = category.createCategory("builtin")
            }
        }
        val integerDataType = AbstractFloatDataType.getFloatDataType(float.width.toInt(), dtm)
        val dataType = TypedefDataType(declaration.name, integerDataType)
        types[declaration.name] = actualCategory.addDataType(dataType, DataTypeConflictHandler.REPLACE_HANDLER)
    }

    private fun defineAlias(declaration: TypeDeclaration, category: Category) {
        val alias = declaration.type as TypeReference
        val dataType = TypedefDataType(declaration.name, types[alias.getDeclaration().name]!!)
        types[declaration.name] = category.addDataType(dataType, DataTypeConflictHandler.REPLACE_HANDLER)
    }

    private fun defineVoid(declaration: TypeDeclaration, category: Category) {
        if (declaration.name == "void" && category.isRoot) {
            types[declaration.name] = VoidDataType.dataType.clone(dtm)
        } else {
            val dataType = TypedefDataType(declaration.name, VoidDataType())
            types[declaration.name] = category.addDataType(dataType, DataTypeConflictHandler.KEEP_HANDLER)
        }
    }

    private fun defineBoolean(declaration: TypeDeclaration, category: Category) {
        if (declaration.name == "bool" && category.isRoot) {
            types[declaration.name] = BooleanDataType.dataType.clone(dtm)
        } else {
            val dataType = TypedefDataType(declaration.name, BooleanDataType())
            types[declaration.name] = category.addDataType(dataType, DataTypeConflictHandler.KEEP_HANDLER)
        }
    }
}

class GdtBuilder(val dtm: DataTypeManager) {
    private var transaction: Int = 0

    private fun start() {
        transaction = dtm.startTransaction("Creating types");
    }

    private fun finish() {
        dtm.endTransaction(transaction, true)
    }

    fun import(typeManager: TypeManager) {
        val consumer = GdtBuilderConsumer(dtm)
        start()
        typeManager.applyDeclarations(consumer)
        finish()
    }
}