package cn.iocoder.fazemes.statistics;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.ws.wsdl.wsdl11.DefaultWsdl11Definition;
import org.springframework.xml.xsd.SimpleXsdSchema;

@Configuration(proxyBeanMethods = false)
class SoapConfiguration {
    @Bean
    SimpleXsdSchema productionSchema() {
        return new SimpleXsdSchema(new ClassPathResource("production.xsd"));
    }

    @Bean
    DefaultWsdl11Definition production(SimpleXsdSchema schema) {
        var wsdl = new DefaultWsdl11Definition();
        wsdl.setPortTypeName("Production");
        wsdl.setLocationUri("/ws");
        wsdl.setTargetNamespace(ProductionEndpoint.NS);
        wsdl.setSchema(schema);
        return wsdl;
    }
}
