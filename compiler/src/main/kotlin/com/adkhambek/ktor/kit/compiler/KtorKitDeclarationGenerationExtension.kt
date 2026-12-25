package com.adkhambek.ktor.kit.compiler

import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.descriptors.Visibilities
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.declarations.FirRegularClass
import org.jetbrains.kotlin.fir.declarations.utils.isAbstract
import org.jetbrains.kotlin.fir.declarations.utils.isSuspend
import org.jetbrains.kotlin.fir.extensions.FirDeclarationGenerationExtension
import org.jetbrains.kotlin.fir.extensions.FirDeclarationPredicateRegistrar
import org.jetbrains.kotlin.fir.extensions.MemberGenerationContext
import org.jetbrains.kotlin.fir.extensions.NestedClassGenerationContext
import org.jetbrains.kotlin.fir.extensions.predicate.LookupPredicate
import org.jetbrains.kotlin.fir.extensions.predicateBasedProvider
import org.jetbrains.kotlin.fir.plugin.createConstructor
import org.jetbrains.kotlin.fir.plugin.createMemberFunction
import org.jetbrains.kotlin.fir.plugin.createNestedClass
import org.jetbrains.kotlin.fir.resolve.providers.getRegularClassSymbolByClassId
import org.jetbrains.kotlin.fir.symbols.SymbolInternals
import org.jetbrains.kotlin.fir.symbols.impl.FirClassLikeSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirClassSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirConstructorSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirNamedFunctionSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirRegularClassSymbol
import org.jetbrains.kotlin.fir.types.constructClassLikeType
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.SpecialNames

class KtorKitDeclarationGenerationExtension(session: FirSession) : FirDeclarationGenerationExtension(session) {

    private val clientParamName = Name.identifier("client")

    private val contributesApiPredicate =
        LookupPredicate.BuilderContext.annotated(KtorKitNames.CONTRIBUTES_API)

    override fun FirDeclarationPredicateRegistrar.registerPredicates() {
        register(contributesApiPredicate)
    }

    private fun isContributesApi(symbol: FirClassSymbol<*>): Boolean =
        session.predicateBasedProvider.matches(contributesApiPredicate, symbol)

    @OptIn(SymbolInternals::class)
    private fun hasUserDeclaredImpl(owner: FirClassSymbol<*>): Boolean {
        val regular = owner as? FirRegularClassSymbol ?: return false
        return regular.fir.declarations
            .filterIsInstance<FirRegularClass>()
            .any { it.name == KtorKitNames.IMPL_NAME }
    }

    /** Whether [owner] is a contributed API whose `Impl` this plugin is responsible for. */
    private fun needsGeneratedImpl(owner: FirClassSymbol<*>): Boolean =
        isContributesApi(owner) && !hasUserDeclaredImpl(owner)

    override fun getNestedClassifiersNames(
        classSymbol: FirClassSymbol<*>,
        context: NestedClassGenerationContext,
    ): Set<Name> {
        if (!needsGeneratedImpl(classSymbol)) return emptySet()
        return setOf(KtorKitNames.IMPL_NAME)
    }

    override fun generateNestedClassLikeDeclaration(
        owner: FirClassSymbol<*>,
        name: Name,
        context: NestedClassGenerationContext,
    ): FirClassLikeSymbol<*>? {
        if (name != KtorKitNames.IMPL_NAME) return null
        if (!needsGeneratedImpl(owner)) return null

        val ifaceType = owner.classId.constructClassLikeType(emptyArray(), false)
        val newClass = createNestedClass(
            owner = owner,
            name = KtorKitNames.IMPL_NAME,
            key = KtorKitPluginKey,
            classKind = ClassKind.CLASS,
        ) {
            modality = Modality.FINAL
            visibility = Visibilities.Public
            superType(ifaceType)
        }
        return newClass.symbol
    }

    override fun getCallableNamesForClass(
        classSymbol: FirClassSymbol<*>,
        context: MemberGenerationContext,
    ): Set<Name> {
        val iface = interfaceOfGeneratedImpl(classSymbol) ?: return emptySet()
        return abstractFunctionsOf(iface).map { it.name }.toSet() + SpecialNames.INIT
    }

    override fun generateConstructors(context: MemberGenerationContext): List<FirConstructorSymbol> {
        val owner = context.owner
        if (interfaceOfGeneratedImpl(owner) == null) return emptyList()

        val ktorClientType = KtorKitNames.KTOR_CLIENT_ID.constructClassLikeType(emptyArray(), false)
        val ctor = createConstructor(
            owner = owner,
            key = KtorKitPluginKey,
            isPrimary = true,
        ) {
            valueParameter(clientParamName, ktorClientType)
        }
        return listOf(ctor.symbol)
    }

    override fun generateFunctions(
        callableId: CallableId,
        context: MemberGenerationContext?,
    ): List<FirNamedFunctionSymbol> {
        val owner = context?.owner ?: return emptyList()
        val iface = interfaceOfGeneratedImpl(owner) ?: return emptyList()

        val abstractFn = abstractFunctionsOf(iface)
            .firstOrNull { it.name == callableId.callableName }
            ?: return emptyList()

        val isSuspendFn = isSuspendFunction(abstractFn)
        val fn = createMemberFunction(
            owner = owner,
            key = KtorKitPluginKey,
            name = abstractFn.name,
            returnType = abstractFn.resolvedReturnType,
        ) {
            modality = Modality.FINAL
            visibility = Visibilities.Public
            for (p in abstractFn.valueParameterSymbols) {
                valueParameter(p.name, p.resolvedReturnType)
            }
            status {
                isOverride = true
                isSuspend = isSuspendFn
            }
        }
        return listOf(fn.symbol)
    }

    @OptIn(SymbolInternals::class)
    private fun abstractFunctionsOf(iface: FirRegularClassSymbol): List<FirNamedFunctionSymbol> =
        iface.declarationSymbols
            .filterIsInstance<FirNamedFunctionSymbol>()
            .filter { it.fir.isAbstract }

    @OptIn(SymbolInternals::class)
    private fun isSuspendFunction(symbol: FirNamedFunctionSymbol): Boolean = symbol.fir.isSuspend

    /** The interface [classSymbol] implements, or null when it is not an `Impl` this plugin generated. */
    private fun interfaceOfGeneratedImpl(classSymbol: FirClassSymbol<*>): FirRegularClassSymbol? {
        if (classSymbol.classId.shortClassName != KtorKitNames.IMPL_NAME) return null
        val outerId = classSymbol.classId.outerClassId ?: return null
        return session.getRegularClassSymbolByClassId(outerId)?.takeIf { needsGeneratedImpl(it) }
    }
}
