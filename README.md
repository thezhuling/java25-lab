# java25-lab

Learning Java 25 and Spring Boot 4.2 by writing one service twice: once the Java 11 / Boot 2.7 way, once the modern way,
then measuring what actually changed.

The service is a **quote aggregator**: take a route query, call three simulated suppliers in parallel, merge and compare
prices, store the result in MySQL, return it. All data is made up.

Work in progress; each lesson arrives as its own pull request.
