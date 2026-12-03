// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.bad;

import com.oliviadb.data.repository.EnableOliviaDbRepositories;
import com.oliviadb.data.repository.OliviaDbRepository;
import com.oliviadb.data.test.BankApp.Customer;
import java.util.List;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;

/** An application with a query method that has no cheap plan and no @Scan. */
@SpringBootConfiguration
@EnableAutoConfiguration
@EnableOliviaDbRepositories(considerNestedRepositories = true)
public class BadApp {
    public interface BadCustomers extends OliviaDbRepository<Customer, String> {
        List<Customer> findByCity(String city);
    }
}
