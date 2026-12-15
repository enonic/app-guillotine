package com.enonic.app.guillotine.graphql;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.mockito.Mockito;

import graphql.schema.GraphQLSchema;

import com.enonic.app.guillotine.BuiltinContentTypesAccessor;
import com.enonic.app.guillotine.BuiltinMacros;
import com.enonic.app.guillotine.GuillotineConfig;
import com.enonic.app.guillotine.GuillotineConfigService;
import com.enonic.app.guillotine.ModifyUnknownFieldMode;
import com.enonic.app.guillotine.ServiceFacade;
import com.enonic.app.guillotine.graphql.factory.TestFixtures;
import com.enonic.app.guillotine.graphql.helper.CastHelper;
import com.enonic.app.guillotine.graphql.transformer.ExtensionsExtractorService;
import com.enonic.app.guillotine.mapper.ExecutionResultMapper;
import com.enonic.app.guillotine.mapper.GuillotineMapGenerator;
import com.enonic.xp.app.Application;
import com.enonic.xp.app.ApplicationKey;
import com.enonic.xp.app.ApplicationService;
import com.enonic.xp.app.Applications;
import com.enonic.xp.config.ConfigBuilder;
import com.enonic.xp.content.ContentConstants;
import com.enonic.xp.context.Context;
import com.enonic.xp.context.ContextAccessor;
import com.enonic.xp.context.ContextBuilder;
import com.enonic.xp.event.EventPublisher;
import com.enonic.xp.macro.MacroDescriptorService;
import com.enonic.xp.portal.script.PortalScriptService;
import com.enonic.xp.portal.url.PortalUrlService;
import com.enonic.xp.repository.RepositoryId;
import com.enonic.xp.resource.ResourceKey;
import com.enonic.xp.resource.ResourceService;
import com.enonic.xp.schema.content.CmsFormFragmentService;
import com.enonic.xp.schema.content.ContentType;
import com.enonic.xp.schema.content.ContentTypeService;
import com.enonic.xp.schema.content.ContentTypes;
import com.enonic.xp.schema.mixin.MixinDescriptors;
import com.enonic.xp.security.RoleKeys;
import com.enonic.xp.security.User;
import com.enonic.xp.security.auth.AuthenticationInfo;
import com.enonic.xp.testing.ScriptTestSupport;
import com.enonic.xp.util.Version;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

public class BaseGraphQLIntegrationTest
    extends ScriptTestSupport
{
    private GraphQLApi bean;

    protected ServiceFacade serviceFacade;

    protected GuillotineConfigService guillotineConfigService;

    protected ApplicationService applicationService;

    protected ExtensionsExtractorService extensionsExtractorService;

    protected SchemaProvider schemaProvider;

    @Override
    protected void initialize()
        throws Exception
    {
        super.initialize();

        this.applicationService = mock( ApplicationService.class );

        final Applications applications = Applications.from( createApplications() );
        when( applicationService.getInstalledApplications() ).thenReturn( applications );

        final PortalScriptService scriptService = mock( PortalScriptService.class );

        when( scriptService.execute( any() ) ).thenAnswer( invocation -> {
            ResourceKey resourceKey = (ResourceKey) invocation.getArguments()[0];
            return runScript( resolveScript( resourceKey ) );
        } );

        this.extensionsExtractorService = new ExtensionsExtractorService( applicationService, getResourceService(), scriptService );

        this.serviceFacade = mock( ServiceFacade.class );

        final ComponentDescriptorService componentDescriptorService = mock( ComponentDescriptorService.class );

        when( componentDescriptorService.getMacroDescriptors( Mockito.anyList() ) ).thenReturn( BuiltinMacros.getSystemMacroDescriptors() );

        when( componentDescriptorService.getMixins( anyString() ) ).thenReturn(
            MixinDescriptors.from( TestFixtures.CAMERA_METADATA, TestFixtures.IMAGE_METADATA, TestFixtures.GPS_METADATA ) );

        final ContentTypeService contentTypeService = mock( ContentTypeService.class );

        when( contentTypeService.getAll() ).thenReturn( createContentTypes() );

        final PortalUrlService portalUrlService = mock( PortalUrlService.class );


        MacroDescriptorService macroDescriptorService = mock( MacroDescriptorService.class );

        when( serviceFacade.getComponentDescriptorService() ).thenReturn( componentDescriptorService );
        when( serviceFacade.getContentTypeService() ).thenReturn( contentTypeService );
        when( serviceFacade.getContentService() ).thenReturn( contentService );
        when( serviceFacade.getPortalUrlService() ).thenReturn( portalUrlService );

        guillotineConfigService = spy( new GuillotineConfigService() );
        guillotineConfigService.activate( mock( GuillotineConfig.class, invocation -> invocation.getMethod().getDefaultValue() ) );
        when( guillotineConfigService.getModifyUnknownFieldMode() ).thenReturn( ModifyUnknownFieldMode.WARN );

        CmsFormFragmentService cmsFormFragmentService = mock( CmsFormFragmentService.class );
        when( cmsFormFragmentService.inlineFormItems( any() ) ).thenReturn( null );

        when( serviceFacade.getCmsFormFragmentService() ).thenReturn( cmsFormFragmentService );

        addService( ServiceFacade.class, serviceFacade );
        addService( ExtensionsExtractorService.class, extensionsExtractorService );
        addService( ApplicationService.class, applicationService );
        addService( PortalUrlService.class, portalUrlService );
        addService( MacroDescriptorService.class, macroDescriptorService );
        addService( GuillotineConfigService.class, guillotineConfigService );
        addService( CmsFormFragmentService.class, cmsFormFragmentService );

        this.schemaProvider =
            new SchemaProvider( serviceFacade, applicationService, extensionsExtractorService, guillotineConfigService,
                                mock( EventPublisher.class ) );
        addService( SchemaProvider.class, schemaProvider );

        createGraphQLApiBean();
    }

    public GraphQLApi getBean()
    {
        return bean;
    }


    protected List<ContentType> getCustomContentTypes()
    {
        return new ArrayList<>();
    }

    protected Map<String, Object> executeQuery( final GraphQLSchema graphQLSchema, final String query )
    {
        return executeQuery( graphQLSchema, query, ImageTransformations.ALLOWED );
    }

    protected Map<String, Object> executeQuery( final GraphQLSchema graphQLSchema, final String query,
                                                final ImageTransformations imageTransformations )
    {
        ExecutionResultMapper executionResultMapper = createAdminContext().callWith(
            () -> (ExecutionResultMapper) bean.execute( graphQLSchema, query, null, imageTransformations ) );

        GuillotineMapGenerator generator = new GuillotineMapGenerator();
        executionResultMapper.serialize( generator );

        return CastHelper.cast( generator.getRoot() );
    }

    protected Object getFieldFromGuillotine( final Map<String, Object> response, final String fieldName )
    {
        Map<String, Object> data = CastHelper.cast( response.get( "data" ) );
        Map<String, Object> guillotineField = CastHelper.cast( data.get( "guillotine" ) );
        return guillotineField.get( fieldName );
    }

    private void createGraphQLApiBean()
    {
        this.bean = new GraphQLApi();
        this.bean.initialize( () -> serviceFacade, () -> applicationService, () -> extensionsExtractorService,
                              () -> guillotineConfigService );
    }

    private ResourceService getResourceService()
        throws Exception
    {
        Field resourceServiceField = BaseGraphQLIntegrationTest.class.getSuperclass().getDeclaredField( "resourceService" );
        resourceServiceField.setAccessible( true );
        return (ResourceService) resourceServiceField.get( this );
    }

    /**
     * Applications whose {@code guillotine/guillotine.js} extensions take part in the schema. Override to add more.
     */
    protected List<Application> createApplications()
    {
        return List.of( createApplication( "myapplication" ) );
    }

    /**
     * Test resources are looked up by path only, regardless of application key. Override to point an application's
     * {@code guillotine/guillotine.js} to another script under {@code src/test/resources}.
     */
    protected ResourceKey resolveScript( final ResourceKey resourceKey )
    {
        return resourceKey;
    }

    protected Application createApplication( final String key )
    {
        final Application application = mock( Application.class );

        when( application.getKey() ).thenReturn( ApplicationKey.from( key ) );
        when( application.getVersion() ).thenReturn( Version.emptyVersion );
        when( application.getClassLoader() ).thenReturn( getClass().getClassLoader() );
        when( application.isStarted() ).thenReturn( true );
        when( application.getConfig() ).thenReturn( ConfigBuilder.create().build() );

        return application;
    }

    private ContentTypes createContentTypes()
    {
        List<ContentType> types = new ArrayList<>( BuiltinContentTypesAccessor.getAll().getList() );
        types.addAll( getCustomContentTypes() );
        return ContentTypes.from( types );
    }

    protected Context createAdminContext()
    {
        return ContextBuilder.copyOf( ContextAccessor.current() ).repositoryId( RepositoryId.from( "com.enonic.cms.myproject" ) ).branch(
            ContentConstants.BRANCH_DRAFT ).authInfo(
            AuthenticationInfo.create().principals( RoleKeys.AUTHENTICATED, RoleKeys.ADMIN ).user( User.anonymous() ).build() ).build();
    }

}
