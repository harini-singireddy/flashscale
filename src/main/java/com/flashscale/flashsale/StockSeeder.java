package com.flashscale.flashsale;

import com.flashscale.catalog.Product;
import com.flashscale.catalog.ProductRepository;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class StockSeeder implements ApplicationRunner {

    private final ProductRepository products;
    private final StockService stockService;

    public StockSeeder(ProductRepository products, StockService stockService) {
        this.products = products;
        this.stockService = stockService;
    }

    @Override
    public void run(ApplicationArguments args) {
        for (Product p : products.findAll()) {
            stockService.seedIfAbsent(p.getId(), p.getStock());
        }
    }
}
