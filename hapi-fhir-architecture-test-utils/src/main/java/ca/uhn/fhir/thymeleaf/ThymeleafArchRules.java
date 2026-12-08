package ca.uhn.fhir.thymeleaf;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.SourceCodeLocation;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.thymeleaf.model.IModel;
import org.thymeleaf.processor.element.IElementTagStructureHandler;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.util.Set;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;

/**
 * ArchUnit rules for code that extends Thymeleaf. Apply them from an {@code @AnalyzeClasses} test with
 * {@code @ArchTest static final ArchRule myRule = ThymeleafArchRules.CONTENT_IS_NEVER_INSERTED_AS_PROCESSABLE;}.
 */
// Created by Claude Opus 5.5
public final class ThymeleafArchRules {

	/**
	 * The {@link IElementTagStructureHandler} methods that take the content to insert and then
	 * {@code boolean processable}, each as its name and JVM descriptor, such as
	 * {@code replaceWith(Ljava/lang/CharSequence;Z)V}. {@link Class#getMethod} throws if Thymeleaf changes one of
	 * these signatures, so every test that uses the rule errors out instead of silently checking nothing.
	 */
	private static final Set<String> METHODS_WITH_PROCESSABLE_FLAG = Set.of(
			nameAndDescriptor("replaceWith", CharSequence.class),
			nameAndDescriptor("replaceWith", IModel.class),
			nameAndDescriptor("setBody", CharSequence.class),
			nameAndDescriptor("setBody", IModel.class),
			nameAndDescriptor("insertImmediatelyAfter", IModel.class));

	/**
	 * Every call to a method in {@link #METHODS_WITH_PROCESSABLE_FLAG} must pass the constant {@code false} as
	 * {@code processable}. ArchUnit records which methods a class calls but not the arguments, so the rule reads
	 * the bytecode of each class that calls the handler to see what it passes.
	 */
	public static final ArchRule CONTENT_IS_NEVER_INSERTED_AS_PROCESSABLE = classes()
			.should(passFalseAsProcessableFlag())
			.because("Thymeleaf runs processable content through the template engine, so an inline expression "
					+ "such as [[${...}]] in it is evaluated on the server");

	private ThymeleafArchRules() {}

	/**
	 * Adds {@code boolean processable} as the last parameter itself, because {@link #lastArgumentIsLiteralFalse}
	 * relies on it being last.
	 */
	private static String nameAndDescriptor(String theName, Class<?> theContentType) {
		try {
			Method method = IElementTagStructureHandler.class.getMethod(theName, theContentType, boolean.class);
			return theName + Type.getMethodDescriptor(method);
		} catch (NoSuchMethodException e) {
			throw new IllegalStateException(
					"Thymeleaf's IElementTagStructureHandler no longer has " + theName
							+ ", so ThymeleafArchRules needs updating",
					e);
		}
	}

	private static ArchCondition<JavaClass> passFalseAsProcessableFlag() {
		return new ArchCondition<>("pass only a literal false as the processable flag of IElementTagStructureHandler") {
			@Override
			public void check(JavaClass theClass, ConditionEvents theEvents) {
				// ArchUnit already holds every class's calls in memory, so only the few classes that call
				// IElementTagStructureHandler have their bytecode read
				boolean callsTagStructureHandler = theClass.getMethodCallsFromSelf().stream()
						.anyMatch(call -> call.getTargetOwner().isEquivalentTo(IElementTagStructureHandler.class));
				if (callsTagStructureHandler) {
					reportCallsNotPassingFalse(theClass, theEvents);
				}
			}
		};
	}

	private static void reportCallsNotPassingFalse(JavaClass theClass, ConditionEvents theEvents) {
		ClassNode classNode = readClassNode(theClass);
		for (MethodNode method : classNode.methods) {
			// A line number marker comes before the instructions of its source line, so this is the call's line
			int line = -1;
			for (AbstractInsnNode instruction : method.instructions) {
				if (instruction instanceof LineNumberNode lineNumber) {
					line = lineNumber.line;
				} else if (instruction instanceof MethodInsnNode call
						&& isCallToMethodWithProcessableFlag(call)
						&& !lastArgumentIsLiteralFalse(call)) {
					String message = theClass.getName() + "." + method.name + SourceCodeLocation.of(theClass, line)
							+ " calls " + call.name + " with a processable flag that is not a literal false";
					theEvents.add(SimpleConditionEvent.violated(theClass, message));
				}
			}
		}
	}

	/**
	 * In bytecode, each call instruction records the declared type it is called on, the method name and the
	 * descriptor. Processors receive the handler as {@link IElementTagStructureHandler}, so their calls record that
	 * interface.
	 */
	private static boolean isCallToMethodWithProcessableFlag(MethodInsnNode theCall) {
		return theCall.owner.equals(Type.getInternalName(IElementTagStructureHandler.class))
				&& METHODS_WITH_PROCESSABLE_FLAG.contains(theCall.name + theCall.desc);
	}

	/**
	 * Java pushes a call's arguments in order, so the instruction just before the call pushes the last argument,
	 * which is {@code processable} for every method in {@link #METHODS_WITH_PROCESSABLE_FLAG}. A literal {@code false}
	 * compiles to {@code iconst_0}. Anything else, such as {@code true}, a variable or a method call, fails the rule.
	 */
	private static boolean lastArgumentIsLiteralFalse(MethodInsnNode theCall) {
		AbstractInsnNode previous = theCall.getPrevious();
		// Labels, line numbers and frames are markers, not instructions, and have an opcode of -1
		while (previous != null && previous.getOpcode() < 0) {
			previous = previous.getPrevious();
		}
		return previous != null && previous.getOpcode() == Opcodes.ICONST_0;
	}

	private static ClassNode readClassNode(JavaClass theClass) {
		ClassNode retVal = new ClassNode();
		try (InputStream stream =
				theClass.getSource().orElseThrow().getUri().toURL().openStream()) {
			new ClassReader(stream).accept(retVal, 0);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return retVal;
	}
}
