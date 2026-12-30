/*-
 * #%L
 * HAPI FHIR JPA Server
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
package ca.uhn.fhir.jpa.search.builder.models;

import ca.uhn.fhir.i18n.Msg;
import ca.uhn.fhir.jpa.dao.IResultIterator;
import ca.uhn.fhir.rest.api.server.storage.IResourcePersistentId;

import java.io.IOException;
import java.util.NoSuchElementException;

/**
 * An empty iterator to return when searches are skipped.
 * Use only when we know that no results will be returned from a search.
 */
public class EmptyResultsIterator<T extends IResourcePersistentId<?>> implements IResultIterator<T> {
	@Override
	public int getSkippedCount() {
		return 0;
	}

	@Override
	public int getNonSkippedCount() {
		return 0;
	}

	@Override
	public void close() throws IOException {}

	@Override
	public boolean hasNext() {
		return false;
	}

	@Override
	public T next() {
		throw new NoSuchElementException(Msg.code(3090) + "EmptyResultsIterator never returns results by design");
	}
}
