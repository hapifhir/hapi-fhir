package ca.uhn.fhir.jpa.search.builder.models;

import ca.uhn.fhir.jpa.dao.IResultIterator;
import ca.uhn.fhir.rest.api.server.storage.IResourcePersistentId;

import java.io.IOException;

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
		return null;
	}
}
