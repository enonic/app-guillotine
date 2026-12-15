/* global __ */

const schemaProvider = __.newBean('com.enonic.app.guillotine.graphql.SchemaProviderBean');

exports.executeGraphQLQuery = function (query, variables) {
    return JSON.stringify(__.toNativeObject(schemaProvider.execute(query, __.toScriptValue(variables))));
};
