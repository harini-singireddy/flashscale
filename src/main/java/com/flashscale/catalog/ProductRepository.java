package com.flashscale.catalog;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface ProductRepository extends JpaRepository<Product, Long> {

    @Query(value = "SELECT pg_sleep(2), p.* FROM products p WHERE p.id = :id", nativeQuery = true)
    Optional<Product> findByIdSlow(@Param("id") Long id);
}
