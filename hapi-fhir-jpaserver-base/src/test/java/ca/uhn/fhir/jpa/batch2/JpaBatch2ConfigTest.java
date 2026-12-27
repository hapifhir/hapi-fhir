package ca.uhn.fhir.jpa.batch2;

import ca.uhn.fhir.batch2.api.IJobCoordinator;
import ca.uhn.fhir.batch2.api.IJobPersistence;
import ca.uhn.fhir.batch2.coordinator.JobCoordinatorImpl;
import ca.uhn.fhir.broker.api.IBrokerClient;
import ca.uhn.fhir.interceptor.api.IInterceptorService;
import ca.uhn.fhir.jpa.dao.data.IBatch2AttachmentChunkRepository;
import ca.uhn.fhir.jpa.dao.data.IBatch2AttachmentRepository;
import ca.uhn.fhir.jpa.dao.data.IBatch2JobInstanceRepository;
import ca.uhn.fhir.jpa.dao.data.IBatch2WorkChunkMetadataViewRepository;
import ca.uhn.fhir.jpa.dao.data.IBatch2WorkChunkRepository;
import ca.uhn.fhir.jpa.dao.tx.IHapiTransactionService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

// Created by Claude Sonnet 5.5
class JpaBatch2ConfigTest {

	/**
	 * The configuration declares the {@link IJobPersistence} bean that its other beans use. Any bean may be the first
	 * to ask for that bean or for one of those others, so neither order may close a circular dependency.
	 */
	@ParameterizedTest
	@MethodSource("firstRequestedBeans")
	void testContextStartup_whenBeanIsRequestedBeforeTheConfigurationExists_createsItWithoutCircularReference(
			Class<?> theFirstRequestedType, Class<?> theExpectedImplementation) {
		try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
			// Setup: lazy beans make the test decide which bean is created first
			context.setAllowCircularReferences(false);
			context.register(JpaBatch2Config.class);
			Stream.of(
							IBrokerClient.class,
							IHapiTransactionService.class,
							IInterceptorService.class,
							EntityManager.class,
							IBatch2AttachmentRepository.class,
							IBatch2AttachmentChunkRepository.class,
							IBatch2JobInstanceRepository.class,
							IBatch2WorkChunkRepository.class,
							IBatch2WorkChunkMetadataViewRepository.class)
					.forEach(type -> registerMock(context, type));
			context.addBeanFactoryPostProcessor(beanFactory -> {
				// This bean creates other beans while the context refreshes, before the test can ask for one
				((BeanDefinitionRegistry) beanFactory).removeBeanDefinition("batch2JobRegisterer");
				Stream.of(beanFactory.getBeanDefinitionNames())
						.forEach(name -> beanFactory.getBeanDefinition(name).setLazyInit(true));
			});
			context.refresh();

			// Test
			Object bean = context.getBean(theFirstRequestedType);

			// Verify
			assertThat(bean).isInstanceOf(theExpectedImplementation);
			assertThat(context.getBean(IJobPersistence.class)).isInstanceOf(JpaJobPersistenceImpl.class);
		}
	}

	private static Stream<Arguments> firstRequestedBeans() {
		return Stream.of(
				Arguments.of(IJobPersistence.class, JpaJobPersistenceImpl.class),
				Arguments.of(IJobCoordinator.class, JobCoordinatorImpl.class));
	}

	private static <T> void registerMock(AnnotationConfigApplicationContext theContext, Class<T> theType) {
		theContext.registerBean(theType, () -> mock(theType));
	}
}
