package com.enonic.app.guillotine.graphql;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import graphql.schema.GraphQLSchema;

import com.enonic.app.guillotine.GuillotineConfigService;
import com.enonic.app.guillotine.ServiceFacade;
import com.enonic.app.guillotine.graphql.transformer.ExtensionsExtractorService;
import com.enonic.xp.app.ApplicationService;
import com.enonic.xp.event.Event;
import com.enonic.xp.event.EventListener;
import com.enonic.xp.event.EventPublisher;

/**
 * Holds the one cached GraphQL schema and rebuilds it lazily.
 * <p>
 * Application events only mark the cached schema as stale; nothing is rebuilt until the next query asks for the schema.
 * Any number of events arriving before that query are coalesced into a single rebuild, and queries arriving while a rebuild
 * is in progress wait for it instead of starting another one.
 */
@Component(immediate = true, service = {SchemaProvider.class, EventListener.class})
public class SchemaProvider
    implements EventListener
{
    private static final Logger LOG = LoggerFactory.getLogger( SchemaProvider.class );

    // Mirrors com.enonic.xp.core.impl.app.event.ApplicationEvents, which is internal to XP core-app.
    private static final String APPLICATION_EVENT_TYPE = "application";

    private static final String EVENT_TYPE_KEY = "eventType";

    private static final Set<String> INVALIDATING_EVENT_TYPES = Set.of( "STARTED", "STOPPED", "UNINSTALLED", "UPDATED" );

    // The JS event library prefixes custom event types with "custom."; keep the name the old eventLib.send() produced.
    private static final String SCHEMA_CHANGED_EVENT_TYPE = "custom.com.enonic.app.guillotine-schemaChanged";

    private record Built(GraphQLSchema schema, long generation)
    {
    }

    private final GraphQLApi graphQLApi;

    private final EventPublisher eventPublisher;

    private final Object buildLock = new Object();

    /**
     * Bumped by every invalidation, never reset.
     */
    private final AtomicLong generation = new AtomicLong();

    /**
     * The last build together with the generation it observed before building; null until the first build.
     */
    private volatile Built built;

    @Activate
    public SchemaProvider( @Reference final ServiceFacade serviceFacade, @Reference final ApplicationService applicationService,
                           @Reference final ExtensionsExtractorService extensionsExtractorService,
                           @Reference final GuillotineConfigService guillotineConfigService,
                           @Reference final EventPublisher eventPublisher )
    {
        this( createApi( serviceFacade, applicationService, extensionsExtractorService, guillotineConfigService ), eventPublisher );
    }

    SchemaProvider( final GraphQLApi graphQLApi, final EventPublisher eventPublisher )
    {
        this.graphQLApi = graphQLApi;
        this.eventPublisher = eventPublisher;
    }

    private static GraphQLApi createApi( final ServiceFacade serviceFacade, final ApplicationService applicationService,
                                         final ExtensionsExtractorService extensionsExtractorService,
                                         final GuillotineConfigService guillotineConfigService )
    {
        final GraphQLApi graphQLApi = new GraphQLApi();
        graphQLApi.initialize( () -> serviceFacade, () -> applicationService, () -> extensionsExtractorService,
                               () -> guillotineConfigService );
        return graphQLApi;
    }

    /**
     * Executes a query received over HTTP, which may ask for image transformations as {@link ImageTransformations#ofRequest()}
     * decides.
     */
    public Object execute( final String query, final Map<String, Object> variables )
    {
        return graphQLApi.execute( getSchema(), query, variables, ImageTransformations.ofRequest() );
    }

    public Map<String, Object> executeToSpecification( final String query, final Map<String, Object> variables )
    {
        return graphQLApi.executeToSpecification( getSchema(), query, variables );
    }

    public GraphQLSchema getSchema()
    {
        Built current = this.built;
        if ( current != null && current.generation() == generation.get() )
        {
            return current.schema();
        }
        synchronized ( buildLock )
        {
            current = this.built;
            // Read before building: an invalidation that arrives during the build leaves the result stale on purpose.
            final long wanted = generation.get();
            if ( current != null && current.generation() == wanted )
            {
                return current.schema();
            }
            final GraphQLSchema schema = graphQLApi.createSchema();
            this.built = new Built( schema, wanted );
            LOG.debug( "Guillotine schema built, generation {}", wanted );
            return schema;
        }
    }

    /**
     * Marks the cached schema as stale. Cheap and lock-free, so it is safe to call from the event thread.
     */
    public void invalidate()
    {
        generation.incrementAndGet();
    }

    @Override
    public void onEvent( final Event event )
    {
        if ( event == null || !event.isType( APPLICATION_EVENT_TYPE ) )
        {
            return;
        }
        final String eventType = event.getValueAs( String.class, EVENT_TYPE_KEY ).orElse( null );
        if ( eventType == null || !INVALIDATING_EVENT_TYPES.contains( eventType ) )
        {
            return;
        }
        invalidate();
        if ( event.isLocalOrigin() )
        {
            // UPDATED is already distributed by XP; only the node where the change was made announces it on.
            eventPublisher.publish( Event.create( SCHEMA_CHANGED_EVENT_TYPE ).distributed( true ).build() );
        }
    }
}
