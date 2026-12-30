package ca.uhn.fhir.jpa.subscription.match.matcher.matching;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.interceptor.api.IInterceptorService;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.api.dao.DaoRegistry;
import ca.uhn.fhir.jpa.api.dao.IFhirResourceDao;
import ca.uhn.fhir.jpa.api.svc.IIdHelperService;
import ca.uhn.fhir.jpa.cache.IResourceVersionSvc;
import ca.uhn.fhir.jpa.model.config.PartitionSettings;
import ca.uhn.fhir.jpa.model.dao.JpaPid;
import ca.uhn.fhir.jpa.partition.IRequestPartitionHelperSvc;
import ca.uhn.fhir.jpa.searchparam.config.SearchParamConfig;
import ca.uhn.fhir.jpa.searchparam.matcher.InMemoryMatchResult;
import ca.uhn.fhir.jpa.searchparam.registry.ISearchParamProvider;
import ca.uhn.fhir.jpa.subscription.channel.subscription.SubscriptionChannelFactory;
import ca.uhn.fhir.jpa.subscription.match.config.SubscriptionProcessorConfig;
import ca.uhn.fhir.jpa.subscription.match.deliver.email.IEmailSender;
import ca.uhn.fhir.jpa.model.config.SubscriptionSettings;
import ca.uhn.fhir.jpa.subscription.model.CanonicalSubscription;
import ca.uhn.fhir.jpa.subscription.model.ResourceModifiedMessage;
import ca.uhn.fhir.jpa.subscription.submit.config.SubscriptionSubmitterConfig;
import ca.uhn.fhir.jpa.subscription.submit.interceptor.validator.SubscriptionQueryValidator;
import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import ca.uhn.fhir.rest.server.exceptions.NotImplementedOperationException;
import ca.uhn.fhir.subscription.api.IResourceModifiedMessagePersistenceSvc;
import org.hl7.fhir.r4.model.IdType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.transaction.PlatformTransactionManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = {
	SubscriptionProcessorConfig.class,
	SearchParamConfig.class,
	DaoSubscriptionMatcherTest.MyConfig.class
})
public class DaoSubscriptionMatcherTest {

	@Autowired(required = false)
	private PlatformTransactionManager myTxManager;

	@Autowired
	private DaoSubscriptionMatcher myDaoSubscriptionMatcher;

	@MockitoBean
	private JpaStorageSettings myStorageSettings;
	@MockitoBean
	private ISearchParamProvider mySearchParamProvider;
	@MockitoBean
	private IInterceptorService myInterceptorService;
	@MockitoBean
	private DaoRegistry myDaoRegistry;
	@MockitoBean
	private IValidationSupport myValidationSupport;
	@MockitoBean
	private SubscriptionChannelFactory mySubscriptionChannelFactory;
	@MockitoBean
	private SubscriptionQueryValidator mySubscriptionQueryValidator;

	/**
	 * Make sure that if we're only running the {@link SubscriptionSubmitterConfig}, we don't need
	 * a transaction manager
	 */
	@Test
	public void testSubmitterCanRunWithoutTransactionManager() {
		assertNull(myTxManager);
	}

	/**
	 * The listener matches subscriptions in a loop, so a criteria the database search does not support must not throw:
	 * it would stop the subscriptions after it from being matched. Other failures still throw, so the message is retried.
	 */
	// Created by Claude Fable 5.2
	@Test
	@SuppressWarnings({"unchecked", "rawtypes"})
	void match_searchThrows_onlyNotImplementedIsReportedAsUnsupported() {
		// Setup
		FhirContext ctx = FhirContext.forR4Cached();
		IFhirResourceDao dao = mock(IFhirResourceDao.class);
		when(myDaoRegistry.getSubscriptionDao()).thenReturn(dao);
		when(myDaoRegistry.getResourceDao(any(Class.class))).thenReturn(dao);
		when(dao.validateCriteriaAndReturnResourceDefinition(any())).thenReturn(ctx.getResourceDefinition("Observation"));
		when(dao.search(any(), any()))
				.thenThrow(new NotImplementedOperationException("too many codes"))
				.thenThrow(new InternalErrorException("database unavailable"));

		CanonicalSubscription subscription = new CanonicalSubscription();
		subscription.setCriteriaString("Observation?");
		ResourceModifiedMessage message = new ResourceModifiedMessage();
		message.setPayloadId(new IdType("Observation/1"));

		// Test
		InMemoryMatchResult result = myDaoSubscriptionMatcher.match(subscription, message);

		// Verify
		assertThat(result.matched()).isFalse();
		assertThat(result.supported()).isFalse();
		assertThat(result.getUnsupportedReason()).contains("too many codes");
		assertThatThrownBy(() -> myDaoSubscriptionMatcher.match(subscription, message))
				.isInstanceOf(InternalErrorException.class);
	}

	@Configuration
	public static class MyConfig {

		@Bean	
		public IIdHelperService<JpaPid> idHelperService() {
			return mock(IIdHelperService.class);
		}

		@Bean
		public PartitionSettings partitionSettings() {
			return new PartitionSettings();
		}

		@Bean
		public FhirContext fhirContext() {
			return FhirContext.forR4();
		}

		@Bean
		public IResourceVersionSvc resourceVersionSvc() {
			return mock(IResourceVersionSvc.class, RETURNS_DEEP_STUBS);
		}

		@Bean
		public IRequestPartitionHelperSvc requestPartitionHelperSvc() {
			return mock(IRequestPartitionHelperSvc.class);
		}

		@Bean
		public IEmailSender emailSender(){
			return mock(IEmailSender.class);
		}

		@Bean
		public IResourceModifiedMessagePersistenceSvc resourceModifiedMessagePersistenceSvc() {
			return mock(IResourceModifiedMessagePersistenceSvc.class);
		}

		@Bean
		public SubscriptionSettings subscriptionSettings() {
			return new SubscriptionSettings();
		}
	}

}
