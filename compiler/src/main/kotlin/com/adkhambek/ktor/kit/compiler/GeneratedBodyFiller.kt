package com.adkhambek.ktor.kit.compiler

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageLocation
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSourceLocation
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.builders.IrBlockBodyBuilder
import org.jetbrains.kotlin.ir.builders.IrBuilderWithScope
import org.jetbrains.kotlin.ir.builders.declarations.addField
import org.jetbrains.kotlin.ir.builders.irBlockBody
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irDelegatingConstructorCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irGetField
import org.jetbrains.kotlin.ir.builders.irGetObject
import org.jetbrains.kotlin.ir.builders.irReturn
import org.jetbrains.kotlin.ir.builders.irSetField
import org.jetbrains.kotlin.ir.builders.irString
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrConstructor
import org.jetbrains.kotlin.ir.declarations.IrDeclaration
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrField
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrConstructorCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrFunctionAccessExpression
import org.jetbrains.kotlin.ir.expressions.IrVararg
import org.jetbrains.kotlin.ir.expressions.impl.IrInstanceInitializerCallImpl
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.defaultType
import org.jetbrains.kotlin.ir.types.isMarkedNullable
import org.jetbrains.kotlin.ir.types.makeNotNull
import org.jetbrains.kotlin.ir.types.typeOrNull
import org.jetbrains.kotlin.ir.util.allOverridden
import org.jetbrains.kotlin.ir.util.companionObject
import org.jetbrains.kotlin.ir.util.fileOrNull
import org.jetbrains.kotlin.ir.util.functions
import org.jetbrains.kotlin.ir.util.getAnnotation
import org.jetbrains.kotlin.ir.util.primaryConstructor
import org.jetbrains.kotlin.ir.util.render
import org.jetbrains.kotlin.ir.visitors.IrElementTransformerVoid
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

/** Value parameters, excluding dispatch/extension receivers. */
internal val IrFunction.regularParameters: List<IrValueParameter>
    get() = parameters.filter { it.kind == IrParameterKind.Regular }

/** Declarations this plugin synthesized, identified by origin rather than by name. */
private val IrDeclaration.isKtorKitGenerated: Boolean
    get() = (origin as? IrDeclarationOrigin.GeneratedByPlugin)?.pluginKey == KtorKitPluginKey

/**
 * The function itself plus everything it overrides. Annotations live on the interface
 * declaration, never on the generated override, so every annotation lookup searches here.
 */
private fun IrSimpleFunction.selfAndOverridden(): List<IrSimpleFunction> =
    listOf(this) + allOverridden()

private fun List<IrSimpleFunction>.findAnnotation(fqName: FqName): IrConstructorCall? =
    firstNotNullOfOrNull { it.getAnnotation(fqName) }

/** The type argument at [index]; null when it is absent or a star projection. */
private fun IrType.typeArgumentOrNull(index: Int): IrType? =
    (this as? IrSimpleType)?.arguments?.getOrNull(index)?.typeOrNull

class GeneratedBodyFiller(
    private val pluginContext: IrPluginContext,
    // Deliberately required: defaulting to MessageCollector.NONE would silently turn every
    // reported error into a no-op, downgrading a compile error to a runtime crash.
    private val messageCollector: MessageCollector,
) : IrElementTransformerVoid() {

    /**
     * Reports a user-facing error and yields a `Nothing`-typed placeholder. Because
     * `kotlin.error` returns `Nothing` the stub type-checks wherever a value was
     * expected, so the build fails on the reported diagnostic rather than on an
     * internal exception with a stack trace.
     */
    private fun IrBuilderWithScope.failWith(message: String): IrExpression {
        messageCollector.report(CompilerMessageSeverity.ERROR, message, currentSourceLocation)
        return irCall(errorFn).apply { arguments[0] = irString(message) }
    }

    /**
     * Location of the interface function currently being generated. Without it the error
     * prints with no file or line, which is unhelpful in an interface with many methods.
     * Points at the interface declaration rather than the synthetic override, since that
     * is what the user actually wrote.
     */
    private var currentSourceLocation: CompilerMessageSourceLocation? = null

    private fun sourceLocationOf(fn: IrSimpleFunction): CompilerMessageSourceLocation? {
        val declaration = fn.overriddenSymbols.firstOrNull()?.owner ?: fn
        val file = declaration.fileOrNull ?: return null
        val info = file.fileEntry.getSourceRangeInfo(declaration.startOffset, declaration.endOffset)
        return CompilerMessageLocation.create(
            path = file.fileEntry.name,
            line = info.startLineNumber + 1,
            column = info.startColumnNumber + 1,
            lineContent = null,
        )
    }

    private val ktorClientClassSymbol by lazy {
        pluginContext.referenceClass(KtorKitNames.KTOR_CLIENT_ID)
            ?: error("Cannot find com.adkhambek.ktor.kit.KtorClient")
    }

    private fun functionsNamed(pkg: FqName, name: String) =
        pluginContext.referenceFunctions(CallableId(pkg, Name.identifier(name)))

    private fun rbFn(name: String) =
        pluginContext.referenceFunctions(
            CallableId(KtorKitNames.REQUEST_BUILDER_ID, Name.identifier(name))
        ).first()

    private val beginRequestFn by lazy { functionsNamed(KtorKitNames.PKG, "beginRequest").first() }
    private val rbPathFn by lazy { rbFn("path") }
    private val rbQueryFn by lazy { rbFn("query") }
    private val rbBodyFn by lazy { rbFn("body") }
    private val rbHeaderFn by lazy { rbFn("header") }
    private val rbHeaderMapFn by lazy { rbFn("headerMap") }
    private val rbQueryMapFn by lazy { rbFn("queryMap") }
    private val rbFormEncodedFn by lazy { rbFn("formEncoded") }
    private val rbFieldFn by lazy { rbFn("field") }
    private val rbFieldMapFn by lazy { rbFn("fieldMap") }
    private val rbBodyJsonFn by lazy { rbFn("bodyJson") }
    private val rbMultipartFn by lazy { rbFn("multipart") }
    private val rbPartFn by lazy { rbFn("part") }
    private val rbExecuteAsFlowFn by lazy { rbFn("executeAsFlow") }
    private val rbExecuteAsFlowOfStringFn by lazy { rbFn("executeAsFlowOfString") }
    private val rbUseBaseUrlFn by lazy { rbFn("useBaseUrl") }
    private val rbUseUrlFn by lazy { rbFn("useUrl") }
    private val rbExecuteAsStringFn by lazy { rbFn("executeAsString") }
    private val rbExecuteIgnoringBodyFn by lazy { rbFn("executeIgnoringBody") }
    private val rbExecuteWithDeserializerFn by lazy { rbFn("executeWithDeserializer") }
    private val rbExecuteAsResponseStringFn by lazy { rbFn("executeAsResponseString") }
    private val rbExecuteAsResponseWithDeserializerFn by lazy { rbFn("executeAsResponseWithDeserializer") }

    private val builtinsPkg = FqName("kotlinx.serialization.builtins")
    private val mapSerializerFn by lazy {
        functionsNamed(builtinsPkg, "MapSerializer")
            .firstOrNull { it.owner.regularParameters.size == 2 }
            ?: error("kotlinx.serialization.builtins.MapSerializer not found")
    }
    private val listSerializerFn by lazy {
        functionsNamed(builtinsPkg, "ListSerializer")
            .firstOrNull { it.owner.regularParameters.size == 1 }
            ?: error("kotlinx.serialization.builtins.ListSerializer not found")
    }

    /** Builtin `serializer()` extensions indexed by the FQN of their Companion receiver. */
    private val primitiveSerializerByReceiver: Map<String, IrSimpleFunctionSymbol> by lazy {
        functionsNamed(builtinsPkg, "serializer")
            .mapNotNull { fn ->
                val receiverFqn = fn.owner.parameters
                    .firstOrNull { it.kind == IrParameterKind.ExtensionReceiver }
                    ?.type?.classFqName?.asString()
                receiverFqn?.let { it to fn }
            }
            .toMap()
    }
    private val nullableGetter by lazy {
        val prop = pluginContext.referenceProperties(CallableId(builtinsPkg, Name.identifier("nullable")))
            .firstOrNull() ?: error("kotlinx.serialization.builtins.nullable not found")
        prop.owner.getter?.symbol ?: error("nullable property has no getter")
    }
    private val errorFn by lazy { functionsNamed(FqName("kotlin"), "error").first() }

    override fun visitClass(declaration: IrClass): IrStatement {
        if (declaration.isKtorKitGenerated) {
            processImplClass(declaration)
        }
        return super.visitClass(declaration)
    }

    private fun processImplClass(implClass: IrClass) {
        val ktorClientType = ktorClientClassSymbol.defaultType
        val clientField = implClass.addField {
            name = Name.identifier("client")
            type = ktorClientType
            visibility = DescriptorVisibilities.PRIVATE
            isFinal = true
        }

        val ctor = implClass.primaryConstructor ?: return
        if (ctor.isKtorKitGenerated && ctor.body == null) {
            fillConstructorBody(ctor, implClass, clientField)
        }

        val baseUrl = interfaceBaseUrlOf(implClass)
        for (fn in implClass.functions) {
            if (!fn.isKtorKitGenerated || fn.body != null) continue
            fillMethodBody(fn, clientField, baseUrl)
        }
    }

    private fun fillConstructorBody(ctor: IrConstructor, implClass: IrClass, clientField: IrField) {
        val clientParam = ctor.regularParameters.first()
        val anyCtor = pluginContext.irBuiltIns.anyClass.owner.primaryConstructor
            ?: error("kotlin.Any has no primary constructor")
        val builder = DeclarationIrBuilder(pluginContext, ctor.symbol)
        ctor.body = builder.irBlockBody {
            +irDelegatingConstructorCall(anyCtor)
            +IrInstanceInitializerCallImpl(
                startOffset, endOffset,
                implClass.symbol,
                pluginContext.irBuiltIns.unitType,
            )
            +irSetField(
                receiver = irGet(implClass.thisReceiver!!),
                field = clientField,
                value = irGet(clientParam),
            )
        }
    }

    private fun fillMethodBody(fn: IrSimpleFunction, clientField: IrField, baseUrl: String?) {
        currentSourceLocation = sourceLocationOf(fn)
        // Resolved once: every annotation lookup below walks the same declarations.
        val declarations = fn.selfAndOverridden()
        val httpMethod = httpMethodOf(declarations)
        if (httpMethod == null) {
            stubMethodBody(fn)
            return
        }
        val (verb, pathTemplate) = httpMethod

        val builder = DeclarationIrBuilder(pluginContext, fn.symbol)
        val thisParam = fn.parameters.firstOrNull { it.kind == IrParameterKind.DispatchReceiver }
            ?: error("expected dispatch receiver on ${fn.name}")
        fn.body = builder.irBlockBody {
            // beginRequest is an extension function: arguments[0] is its receiver.
            val rb = irTemporary(
                irCall(beginRequestFn).apply {
                    arguments[0] = irGetField(irGet(thisParam), clientField)
                    arguments[1] = irString(verb)
                    arguments[2] = irString(pathTemplate)
                },
                nameHint = "rb",
            )
            if (baseUrl != null) {
                +rbCall(rbUseBaseUrlFn, rb, irString(baseUrl))
            }
            for ((name, value) in staticHeadersOf(declarations)) {
                +rbCall(rbHeaderFn, rb, irString(name), irString(value))
            }
            if (declarations.findAnnotation(KtorKitNames.FORM_URL_ENCODED) != null) {
                +rbCall(rbFormEncodedFn, rb)
            }
            if (declarations.findAnnotation(KtorKitNames.MULTIPART) != null) {
                +rbCall(rbMultipartFn, rb)
            }
            val parameterLists = declarations.map { it.regularParameters }
            for ((index, param) in fn.regularParameters.withIndex()) {
                // Overridden declarations match the generated override by parameter position.
                bindParameter(rb, param, parameterLists.mapNotNull { it.getOrNull(index) })
            }
            +irReturn(buildExecuteCall(rb, fn.returnType))
        }
    }

    /** Calls the `RequestBuilder` member [fn] on [rb]; arguments[0] is the dispatch receiver. */
    private fun IrBuilderWithScope.rbCall(
        fn: IrSimpleFunctionSymbol,
        rb: IrVariable,
        vararg args: IrExpression,
    ): IrFunctionAccessExpression = irCall(fn).apply {
        arguments[0] = irGet(rb)
        args.forEachIndexed { index, arg -> arguments[index + 1] = arg }
    }

    /**
     * Emits the single `RequestBuilder` call this parameter maps to.
     *
     * Bindings are resolved in declaration order and stop at the first match, so a
     * parameter costs one annotation lookup rather than one per supported annotation.
     *
     * [declarations] is [param] itself followed by its counterparts in the overridden functions.
     */
    private fun IrBlockBodyBuilder.bindParameter(
        rb: IrVariable,
        param: IrValueParameter,
        declarations: List<IrValueParameter>,
    ) {
        val (fqName, annotation) = bindingOrder
            .firstNotNullOfOrNull { fq ->
                declarations.firstNotNullOfOrNull { it.getAnnotation(fq) }?.let { fq to it }
            }
            ?: return

        // `(name, value)` shape — the annotation's string argument names the binding.
        fun named(symbol: IrSimpleFunctionSymbol) =
            rbCall(symbol, rb, irString(constStringArg(annotation)), irGet(param))

        // `(value)` shape — the whole parameter is passed through.
        fun value(symbol: IrSimpleFunctionSymbol) = rbCall(symbol, rb, irGet(param))

        when (fqName) {
            KtorKitNames.PATH -> +named(rbPathFn)
            KtorKitNames.QUERY -> +named(rbQueryFn)
            KtorKitNames.HEADER -> +named(rbHeaderFn)
            KtorKitNames.FIELD -> +named(rbFieldFn)
            KtorKitNames.HEADER_MAP -> +value(rbHeaderMapFn)
            KtorKitNames.QUERY_MAP -> +value(rbQueryMapFn)
            KtorKitNames.FIELD_MAP -> +value(rbFieldMapFn)
            KtorKitNames.URL -> +value(rbUseUrlFn)
            KtorKitNames.PART -> +rbCall(
                rbPartFn,
                rb,
                irString(constStringArg(annotation)),
                irString(constStringArgOrNull(annotation, 1) ?: ""),
                irGet(param),
            )
            KtorKitNames.BODY -> {
                val bodyType = param.type
                if (bodyType.classFqName == KtorKitNames.STRING_FQ_NAME) {
                    +value(rbBodyFn)
                } else {
                    // Symmetric with return types: serialize @Body via kotlinx.serialization
                    +rbCall(rbBodyJsonFn, rb, irGet(param), resolveSerializer(bodyType)).apply {
                        typeArguments[0] = bodyType
                    }
                }
            }
        }
    }

    /** Binding annotations in precedence order — the first one present on a parameter wins. */
    private val bindingOrder = listOf(
        KtorKitNames.PATH,
        KtorKitNames.QUERY,
        KtorKitNames.HEADER,
        KtorKitNames.HEADER_MAP,
        KtorKitNames.QUERY_MAP,
        KtorKitNames.BODY,
        KtorKitNames.FIELD,
        KtorKitNames.FIELD_MAP,
        KtorKitNames.PART,
        KtorKitNames.URL,
    )

    private fun IrBuilderWithScope.buildExecuteCall(rb: IrVariable, returnType: IrType): IrExpression =
        when (returnType.classFqName) {
            KtorKitNames.FLOW_FQ_NAME ->
                wrappedExecute(rb, returnType, "Flow", rbExecuteAsFlowOfStringFn, rbExecuteAsFlowFn)
            KtorKitNames.RESPONSE_FQ_NAME ->
                wrappedExecute(rb, returnType, "Response", rbExecuteAsResponseStringFn, rbExecuteAsResponseWithDeserializerFn)
            KtorKitNames.STRING_FQ_NAME -> rbCall(rbExecuteAsStringFn, rb)
            // Unit has no serializer; run the request and drop the body.
            KtorKitNames.UNIT_FQ_NAME -> rbCall(rbExecuteIgnoringBodyFn, rb)
            else -> deserializingExecute(rb, returnType, rbExecuteWithDeserializerFn)
        }

    /**
     * Handles the `Wrapper<T>` return shapes (`Flow<T>`, `Response<T>`), which differ only
     * in which runtime entry points they call.
     */
    private fun IrBuilderWithScope.wrappedExecute(
        rb: IrVariable,
        returnType: IrType,
        wrapper: String,
        stringFn: IrSimpleFunctionSymbol,
        typedFn: IrSimpleFunctionSymbol,
    ): IrExpression {
        val inner = returnType.typeArgumentOrNull(0) ?: return failWith(starProjectionMessage(wrapper))
        return if (inner.classFqName == KtorKitNames.STRING_FQ_NAME) {
            rbCall(stringFn, rb)
        } else {
            deserializingExecute(rb, inner, typedFn)
        }
    }

    private fun IrBuilderWithScope.deserializingExecute(
        rb: IrVariable,
        type: IrType,
        executeFn: IrSimpleFunctionSymbol,
    ): IrExpression = rbCall(executeFn, rb, resolveSerializer(type)).apply {
        typeArguments[0] = type
    }

    private fun IrBuilderWithScope.resolveSerializer(type: IrType): IrExpression {
        if (type.isMarkedNullable()) {
            val baseType = type.makeNotNull()
            // `nullable` is an extension property: arguments[0] is its receiver.
            return irCall(nullableGetter).apply {
                arguments[0] = resolveSerializer(baseType)
                typeArguments[0] = baseType
            }
        }
        val fqn = type.classFqName
        if (fqn == KtorKitNames.LIST_FQ_NAME) {
            val elemType = type.typeArgumentOrNull(0)
                ?: return failWith(starProjectionMessage("List"))
            return irCall(listSerializerFn).apply {
                arguments[0] = resolveSerializer(elemType)
                typeArguments[0] = elemType
            }
        }
        if (fqn == KtorKitNames.MAP_FQ_NAME) {
            val keyType = type.typeArgumentOrNull(0)
                ?: return failWith(starProjectionMessage("Map"))
            val valueType = type.typeArgumentOrNull(1)
                ?: return failWith(starProjectionMessage("Map"))
            return irCall(mapSerializerFn).apply {
                arguments[0] = resolveSerializer(keyType)
                arguments[1] = resolveSerializer(valueType)
                typeArguments[0] = keyType
                typeArguments[1] = valueType
            }
        }
        val companion = type.classOrNull?.owner?.companionObject()
        // Built-in primitives (String, Int, Long, Boolean, ...) declare `serializer()` as an
        // extension on their Companion; @Serializable classes have it as a Companion member.
        val serializerFn = companion?.let {
            primitiveSerializerByReceiver["${fqn?.asString()}.Companion"] ?: memberSerializerOf(it)
        } ?: return failWith(
            "ktorkit: cannot build a serializer for '${fqn?.asString() ?: type.render()}'. " +
                "Annotate the type with @Serializable and apply the " +
                "kotlinx-serialization compiler plugin."
        )
        return irCall(serializerFn).apply {
            arguments[0] = irGetObject(companion.symbol)
        }
    }

    private fun memberSerializerOf(companion: IrClass): IrSimpleFunctionSymbol? =
        companion.functions
            .firstOrNull { it.name.asString() == "serializer" && it.regularParameters.isEmpty() }
            ?.symbol

    private fun starProjectionMessage(wrapper: String) =
        "ktorkit: $wrapper<*> needs a concrete type argument; star projections are not supported."

    private fun stubMethodBody(fn: IrSimpleFunction) {
        val builder = DeclarationIrBuilder(pluginContext, fn.symbol)
        fn.body = builder.irBlockBody {
            +irReturn(
                irCall(errorFn).apply {
                    arguments[0] = irString("ktorkit: ${fn.name} has no HTTP annotation")
                }
            )
        }
    }

    private fun interfaceBaseUrlOf(implClass: IrClass): String? {
        val iface = implClass.parent as? IrClass ?: return null
        val ann = iface.getAnnotation(KtorKitNames.CONTRIBUTES_API) ?: return null
        return constStringArgOrNull(ann, 0)?.takeIf { it.isNotEmpty() }
    }

    private fun staticHeadersOf(declarations: List<IrSimpleFunction>): List<Pair<String, String>> {
        val ann = declarations.findAnnotation(KtorKitNames.HEADERS) ?: return emptyList()
        val vararg = ann.arguments.getOrNull(0) as? IrVararg ?: return emptyList()
        return vararg.elements.mapNotNull { el ->
            val raw = (el as? IrConst)?.value as? String ?: return@mapNotNull null
            val colonIdx = raw.indexOf(':')
            if (colonIdx <= 0) return@mapNotNull null
            raw.substring(0, colonIdx).trim() to raw.substring(colonIdx + 1).trim()
        }
    }

    /** The HTTP verb and URL template, or null when no verb annotation is present. */
    private fun httpMethodOf(declarations: List<IrSimpleFunction>): Pair<String, String>? =
        KtorKitNames.HTTP_VERB_FQ_NAMES.firstNotNullOfOrNull { (verb, fqName) ->
            declarations.findAnnotation(fqName)?.let { verb to constStringArg(it) }
        }

    private fun constStringArg(ann: IrConstructorCall): String {
        val arg = ann.arguments.getOrNull(0) as? IrConst
            ?: error("annotation argument must be a constant String")
        return arg.value as String
    }

    /** Reads an optional constant String argument; null when the default was used. */
    private fun constStringArgOrNull(ann: IrConstructorCall, index: Int): String? =
        (ann.arguments.getOrNull(index) as? IrConst)?.value as? String
}
