package com.enonic.app.guillotine;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import graphql.schema.GraphQLSchema;

import com.enonic.app.guillotine.graphql.BaseGraphQLIntegrationTest;
import com.enonic.app.guillotine.graphql.ContentFixtures;
import com.enonic.app.guillotine.graphql.ResourceHelper;
import com.enonic.xp.content.ContentId;
import com.enonic.xp.content.ContentIds;
import com.enonic.xp.event.Event;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

public class GuillotineExecutorIntegrationTest
    extends BaseGraphQLIntegrationTest
{
    @Test
    public void execute_round_trips_to_plain_json_without_http()
    {
        when( contentService.getById( ContentId.from( "contentid" ) ) ).thenReturn( ContentFixtures.createMediaContent() );
        when( contentService.getById( ContentId.from( "referenceid_1" ) ) ).thenReturn( ContentFixtures.createMediaContent() );
        when( contentService.getOutboundDependencies( Mockito.any( ContentId.class ) ) ).thenReturn( ContentIds.from( "referenceid_1" ) );

        final GuillotineExecutor executor = new GuillotineExecutor( schemaProvider );

        final Map<String, Object> result = createAdminContext().callWith(
            () -> executor.apply( Map.of( "query", ResourceHelper.readGraphQLQuery( "graphql/getContent.graphql" ) ) ) );

        assertFalse( result.containsKey( "errors" ), () -> "Unexpected errors: " + result.get( "errors" ) );
        assertTrue( result.containsKey( "data" ) );
        assertInstanceOf( Map.class, result.get( "data" ), "result must be plain JDK types (GraphQL spec map)" );
    }

    @Test
    public void schema_is_cached_and_rebuilt_on_invalidate()
    {
        final GraphQLSchema first = schemaProvider.getSchema();
        assertSame( first, schemaProvider.getSchema(), "schema must be cached and reused" );

        schemaProvider.invalidate();

        assertNotSame( first, schemaProvider.getSchema(), "schema must be rebuilt after invalidate" );
    }

    @Test
    public void schema_is_rebuilt_after_application_updated_event()
    {
        final GraphQLSchema first = schemaProvider.getSchema();

        schemaProvider.onEvent( Event.create( "application" )
                                    .distributed( true )
                                    .value( "applicationKey", "myapp" )
                                    .value( "systemApplication", false )
                                    .value( "eventType", "UPDATED" )
                                    .value( "kind", "ContentType" )
                                    .value( "action", "updated" )
                                    .value( "name", "myapp:mytype" )
                                    .build() );

        assertNotSame( first, schemaProvider.getSchema(), "schema must be rebuilt after an application UPDATED event" );
    }
}
