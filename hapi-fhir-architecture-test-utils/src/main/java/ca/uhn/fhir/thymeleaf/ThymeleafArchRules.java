/*-
 * #%L
 * hapi-fhir-architecture-test-utils
 * %%
 * Copyright (C) 2014 - 2026 Smile CDR, Inc.
 * %%
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * #L%
 */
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
	 * Name plus JVM descriptor, which is how bytecode identifies a call's target. Looked up by reflection so a
	 * Thymeleaf signature change fails loudly instead of silently matching nothing.
	 */
	private static final Set<String> METHODS_WITH_PROCESSABLE_FLAG = Set.of(
			nameAndDescriptor("replaceWith", CharSequence.class),
			nameAndDescriptor("replaceWith", IModel.class),
			nameAndDescriptor("setBody", CharSequence.class),
			nameAndDescriptor("setBody", IModel.class),
			nameAndDescriptor("insertImmediatelyAfter", IModel.class));

	/**
	 * Checks that calls to any of METHODS_WITH_PROCESSABLE_FLAG pass in false to the "processable" parameter so that
	 * expression evaluation is disabled. This prevents code execution when thymeleaf renders elements.
	 */
	public static final ArchRule CONTENT_IS_NEVER_INSERTED_AS_PROCESSABLE = classes()
			.should(passFalseAsProcessableFlag())
			.because("Thymeleaf runs processable content through the template engine, so an inline expression "
					+ "such as [[${...}]] in it is evaluated on the server");

	private ThymeleafArchRules() {}

	/**
	 * Constructs JVM descriptor from known method names and parameters
	 */
	private static String nameAndDescriptor(String theName, Class<?> theContentType) {
		try {
			Method method = IElementTagStructureHandler.class.getMethod(theName, theContentType, boolean.class);
			return theName + Type.getMethodDescriptor(method);
		} catch (NoSuchMethodException e) {
			// Only tests use these rules, and test code doesn't get error codes
			// CHECKSTYLE.OFF: HapiErrorCodeUniqueness
			throw new IllegalStateException(
					"Thymeleaf's IElementTagStructureHandler no longer has " + theName
							+ ", so ThymeleafArchRules needs updating",
					e);
			// CHECKSTYLE.ON: HapiErrorCodeUniqueness
		}
	}

	private static ArchCondition<JavaClass> passFalseAsProcessableFlag() {
		return new ArchCondition<>("pass only a literal false as the processable flag of IElementTagStructureHandler") {
			@Override
			public void check(JavaClass theClass, ConditionEvents theEvents) {
				// Reading bytecode is slow, so only read classes that call the IElementTagStructureHandler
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
			// Bytecode doesn't store a line number on each instruction. It puts a marker where each source line
			// starts, so remember the last marker seen to know which line a call is on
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

	/** Check for the {@link IElementTagStructureHandler} class and calls to known methods via their JVM descriptor */
	private static boolean isCallToMethodWithProcessableFlag(MethodInsnNode theCall) {
		return theCall.owner.equals(Type.getInternalName(IElementTagStructureHandler.class))
				&& METHODS_WITH_PROCESSABLE_FLAG.contains(theCall.name + theCall.desc);
	}

	/** The last argument is pushed just before the call, and a literal {@code false} compiles to {@code iconst_0}. */
	private static boolean lastArgumentIsLiteralFalse(MethodInsnNode theCall) {
		AbstractInsnNode previous = theCall.getPrevious();
		// Skip markers such as labels and line numbers, which have an opcode of -1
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
			// CHECKSTYLE.OFF: HapiErrorCodeUniqueness
			throw new UncheckedIOException(e);
			// CHECKSTYLE.ON: HapiErrorCodeUniqueness
		}
		return retVal;
	}
}
