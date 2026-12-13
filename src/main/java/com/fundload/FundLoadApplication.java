package com.fundload;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.Banner;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import com.fundload.cli.FundLoadCli;

@SpringBootApplication
public class FundLoadApplication {

    public static void main(String[] args) {
        System.exit(FundLoadCli.run(args, System.in, System.out, System.err));
    }

    public static ConfigurableApplicationContext startContext() {
        SpringApplication application = new SpringApplication(FundLoadApplication.class);
        application.setBannerMode(Banner.Mode.OFF);
        application.setWebApplicationType(WebApplicationType.NONE);
        return application.run();
    }
}
