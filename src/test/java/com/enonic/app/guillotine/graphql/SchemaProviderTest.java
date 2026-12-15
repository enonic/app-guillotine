package com.enonic.app.guillotine.graphql;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import graphql.schema.GraphQLSchema;

import com.enonic.xp.event.Event;
import com.enonic.xp.event.EventPublisher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class SchemaProviderTest
{
    private GraphQLApi graphQLApi;

    private EventPublisher eventPublisher;

    private SchemaProvider schemaProvider;

    private ExecutorService executor;

    @BeforeEach
    void setUp()
    {
        executor = Executors.newCachedThreadPool();
        graphQLApi = mock( GraphQLApi.class );
        when( graphQLApi.createSchema() ).thenAnswer( invocation -> mock( GraphQLSchema.class ) );
        eventPublisher = mock( EventPublisher.class );
        schemaProvider = new SchemaProvider( graphQLApi, eventPublisher );
    }

    @AfterEach
    void tearDown()
    {
        executor.shutdownNow();
    }

    @Test
    void schema_is_built_once_and_cached()
    {
        final GraphQLSchema first = schemaProvider.getSchema();

        assertSame( first, schemaProvider.getSchema() );
        verify( graphQLApi, times( 1 ) ).createSchema();
    }

    @Test
    void updated_event_marks_dirty_and_next_getSchema_rebuilds()
    {
        final GraphQLSchema first = schemaProvider.getSchema();

        schemaProvider.onEvent( applicationEvent( "UPDATED", "ContentType", true ) );
        verify( graphQLApi, times( 1 ) ).createSchema();

        assertNotSame( first, schemaProvider.getSchema() );
        verify( graphQLApi, times( 2 ) ).createSchema();
    }

    @ParameterizedTest
    @ValueSource(strings = {"STARTED", "STOPPED", "UNINSTALLED"})
    void lifecycle_events_invalidate( final String eventType )
    {
        final GraphQLSchema first = schemaProvider.getSchema();

        schemaProvider.onEvent( applicationEvent( eventType, null, true ) );

        assertNotSame( first, schemaProvider.getSchema() );
    }

    @Test
    void installed_and_foreign_events_are_ignored()
    {
        final GraphQLSchema first = schemaProvider.getSchema();

        schemaProvider.onEvent( applicationEvent( "INSTALLED", null, true ) );
        schemaProvider.onEvent( Event.create( "node" ).value( "eventType", "UPDATED" ).build() );
        schemaProvider.onEvent( Event.create( "application" ).value( "applicationKey", "myapp" ).build() );
        schemaProvider.onEvent( null );

        assertSame( first, schemaProvider.getSchema() );
        verify( graphQLApi, times( 1 ) ).createSchema();
        verify( eventPublisher, never() ).publish( any() );
    }

    @Test
    void local_invalidation_publishes_schemaChanged()
    {
        schemaProvider.onEvent( applicationEvent( "UPDATED", "Mixin", true ) );

        final ArgumentCaptor<Event> captor = ArgumentCaptor.forClass( Event.class );
        verify( eventPublisher, times( 1 ) ).publish( captor.capture() );
        assertEquals( "custom.com.enonic.app.guillotine-schemaChanged", captor.getValue().getType() );
        assertTrue( captor.getValue().isDistributed() );
    }

    @Test
    void remote_updated_invalidates_but_does_not_republish()
    {
        final GraphQLSchema first = schemaProvider.getSchema();

        schemaProvider.onEvent( applicationEvent( "UPDATED", "Part", false ) );

        assertNotSame( first, schemaProvider.getSchema() );
        verify( eventPublisher, never() ).publish( any() );
    }

    @Test
    void burst_of_updates_causes_one_rebuild()
    {
        schemaProvider.getSchema();

        final String[] kinds = {"ContentType", "Mixin", "FormFragment", "CMS", "Part", "Layout", "Page", "Macro", "Application"};
        for ( int i = 0; i < 50; i++ )
        {
            schemaProvider.onEvent( applicationEvent( "UPDATED", kinds[i % kinds.length], i % 2 == 0 ) );
        }
        verify( graphQLApi, times( 1 ) ).createSchema();

        final GraphQLSchema afterBurst = schemaProvider.getSchema();
        assertSame( afterBurst, schemaProvider.getSchema() );
        verify( graphQLApi, times( 2 ) ).createSchema();
    }

    @Test
    void invalidate_during_build_is_not_lost()
        throws Exception
    {
        final CountDownLatch buildStarted = new CountDownLatch( 1 );
        final CountDownLatch releaseBuild = new CountDownLatch( 1 );
        when( graphQLApi.createSchema() ).thenAnswer( invocation -> {
            buildStarted.countDown();
            assertTrue( releaseBuild.await( 5, TimeUnit.SECONDS ), "build was never released" );
            return mock( GraphQLSchema.class );
        } );

        final Future<GraphQLSchema> builtInBackground = executor.submit( schemaProvider::getSchema );

        assertTrue( buildStarted.await( 5, TimeUnit.SECONDS ), "build never started" );
        schemaProvider.invalidate();
        releaseBuild.countDown();
        // Future.get() rethrows any failure of the background build instead of silently leaving a null result.
        final GraphQLSchema staleSchema = builtInBackground.get( 5, TimeUnit.SECONDS );
        assertNotNull( staleSchema );

        final GraphQLSchema afterInvalidate = schemaProvider.getSchema();
        assertNotSame( staleSchema, afterInvalidate, "invalidation during build must force a rebuild" );
        verify( graphQLApi, times( 2 ) ).createSchema();
    }

    @Test
    void concurrent_requests_share_one_build()
        throws Exception
    {
        final CountDownLatch buildStarted = new CountDownLatch( 1 );
        final CountDownLatch releaseBuild = new CountDownLatch( 1 );
        when( graphQLApi.createSchema() ).thenAnswer( invocation -> {
            buildStarted.countDown();
            assertTrue( releaseBuild.await( 5, TimeUnit.SECONDS ), "build was never released" );
            return mock( GraphQLSchema.class );
        } );

        final Future<GraphQLSchema> first = executor.submit( schemaProvider::getSchema );
        assertTrue( buildStarted.await( 5, TimeUnit.SECONDS ), "build never started" );

        final Future<GraphQLSchema> second = executor.submit( schemaProvider::getSchema );
        // give the second request time to block on the build lock before releasing the build
        Thread.sleep( 100 );
        releaseBuild.countDown();

        final GraphQLSchema firstSchema = first.get( 5, TimeUnit.SECONDS );
        final GraphQLSchema secondSchema = second.get( 5, TimeUnit.SECONDS );
        assertNotNull( firstSchema );
        assertSame( firstSchema, secondSchema, "a request arriving mid-build must wait for and reuse that build" );
        verify( graphQLApi, times( 1 ) ).createSchema();
    }

    private static Event applicationEvent( final String eventType, final String kind, final boolean localOrigin )
    {
        final Event.Builder builder = Event.create( "application" )
            .distributed( "UPDATED".equals( eventType ) )
            .localOrigin( localOrigin )
            .value( "applicationKey", "myapp" )
            .value( "systemApplication", false )
            .value( "eventType", eventType );
        if ( kind != null )
        {
            builder.value( "kind", kind ).value( "action", "updated" ).value( "name", "myapp:mytype" );
        }
        return builder.build();
    }
}
